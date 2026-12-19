package com.mike.mymediaserver;

import android.app.*;
import android.content.*;
import android.database.Cursor;
import android.net.*;
import android.net.wifi.WifiManager;
import android.os.*;
import android.provider.DocumentsContract;
import java.io.*;
import java.net.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;

public final class MediaService extends Service {
    static final String START="start", STOP="stop", REFRESH="refresh";
    static volatile MediaService instance; static volatile String status="Server stopped";
    volatile MediaServer server; volatile boolean scanning; volatile int skipped; volatile String scanMessage="";
    final ExecutorService worker=Executors.newSingleThreadExecutor(); final Handler main=new Handler(Looper.getMainLooper());
    WifiManager.MulticastLock multicast; WifiManager.WifiLock wifi; PowerManager.WakeLock wake;
    volatile boolean stopping;
    static Set<String> folders(Context c){return new LinkedHashSet<>(c.getSharedPreferences("media",0).getStringSet("folders",Collections.emptySet()));}
    static String displayFolder(String value){try{String id=DocumentsContract.getTreeDocumentId(Uri.parse(value));int slash=id.lastIndexOf('/');int colon=id.lastIndexOf(':');return id.substring(Math.max(slash,colon)+1);}catch(Exception e){return value;}}
    @Override public void onCreate(){super.onCreate();instance=this;}
    @Override public int onStartCommand(Intent intent,int flags,int startId){
        String action=intent==null?STOP:intent.getAction();
        if(STOP.equals(action)){stopSelf();return START_NOT_STICKY;}
        startForeground(81,notification("Preparing media server"));
        if(REFRESH.equals(action)&&server!=null){worker.execute(this::scan);return START_NOT_STICKY;}
        if(server==null&&!scanning){scanning=true;worker.execute(this::launch);}
        return START_NOT_STICKY;
    }
    Notification notification(String text){
        NotificationManager nm=getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("server","Media server",NotificationManager.IMPORTANCE_LOW));
        PendingIntent open=PendingIntent.getActivity(this,0,new Intent(this,MainActivity.class),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
        PendingIntent stop=PendingIntent.getService(this,1,new Intent(this,MediaService.class).setAction(STOP),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
        return new Notification.Builder(this,"server").setSmallIcon(android.R.drawable.stat_sys_upload).setContentTitle("My Media Server").setContentText(text).setOngoing(true).setContentIntent(open).addAction(new Notification.Action.Builder(null,"Stop server",stop).build()).build();
    }
    void launch(){
        try{
            status="Checking Wi-Fi…";
            ConnectivityManager cm=getSystemService(ConnectivityManager.class);Network selected=null;LinkProperties lp=null;
            for(Network n:cm.getAllNetworks()){NetworkCapabilities cap=cm.getNetworkCapabilities(n);if(cap!=null&&cap.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)){LinkProperties l=cm.getLinkProperties(n);if(l!=null){for(LinkAddress la:l.getLinkAddresses())if(la.getAddress() instanceof Inet4Address){selected=n;lp=l;break;}}}if(selected!=null)break;}
            if(lp==null)throw new IOException("Connect the phone to Wi-Fi first");
            LinkAddress ipv4=null;for(LinkAddress la:lp.getLinkAddresses())if(la.getAddress() instanceof Inet4Address){ipv4=la;break;}
            if(ipv4==null)throw new IOException("Wi-Fi has no IPv4 address");
            NetworkInterface iface=NetworkInterface.getByName(lp.getInterfaceName());if(iface==null)throw new IOException("Wi-Fi interface unavailable");
            if(stopping)return;
            WifiManager wm=(WifiManager)getApplicationContext().getSystemService(WIFI_SERVICE);
            multicast=wm.createMulticastLock("media-discovery");multicast.setReferenceCounted(false);multicast.acquire();
            wifi=wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF,"media-wifi");wifi.setReferenceCounted(false);wifi.acquire();
            wake=getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"MyMediaServer:stream");wake.setReferenceCounted(false);wake.acquire();
            String id=getSharedPreferences("media",0).getString("uuid","");if(id.isEmpty()){id=UUID.randomUUID().toString();getSharedPreferences("media",0).edit().putString("uuid",id).apply();}
            MediaServer s=new MediaServer(ipv4.getAddress(),iface,ipv4.getPrefixLength(),id,new MediaServer.Source(){public InputStream open(MediaServer.Item item,long offset)throws IOException{return MediaService.this.open(item,offset);} public byte[] thumb(MediaServer.Item item)throws IOException{return artwork(item);}});
            if(stopping){s.close();return;}try{s.start();}catch(IOException ex){s.close();throw ex;}server=s;
            if(stopping){s.close();return;}status="Server running";scan();main.postDelayed(networkCheck,3000);main.postDelayed(autoScan,300000);
        }catch(Exception e){status="Could not start: "+e.getMessage();main.post(this::stopSelf);}finally{scanning=false;}
    }
    final Runnable networkCheck=new Runnable(){public void run(){if(stopping||server==null)return;try{ConnectivityManager cm=getSystemService(ConnectivityManager.class);boolean found=false;for(Network n:cm.getAllNetworks()){NetworkCapabilities cap=cm.getNetworkCapabilities(n);LinkProperties lp=cm.getLinkProperties(n);if(cap!=null&&cap.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)&&lp!=null)for(LinkAddress a:lp.getLinkAddresses())if(a.getAddress().equals(server.address))found=true;}if(!found){status="Wi-Fi changed — restart server";stopSelf();return;}}catch(Exception e){status="Wi-Fi lost — restart server";stopSelf();return;}main.postDelayed(this,3000);}};
    final Runnable autoScan=new Runnable(){public void run(){if(stopping||server==null)return;if(!scanning)worker.execute(()->scan());main.postDelayed(this,300000);}};
    byte[] artwork(MediaServer.Item item)throws IOException{
        android.graphics.Bitmap bitmap=null;Uri uri=Uri.parse(item.uri);
        try{
            if(Build.VERSION.SDK_INT>=29)try{bitmap=getContentResolver().loadThumbnail(uri,new android.util.Size(320,200),null);}catch(Exception ignored){}
            if(bitmap==null&&item.group.equals("Videos")){android.media.MediaMetadataRetriever mm=new android.media.MediaMetadataRetriever();try{mm.setDataSource(this,uri);if(Build.VERSION.SDK_INT>=27)bitmap=mm.getScaledFrameAtTime(-1,android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC,320,200);else bitmap=mm.getFrameAtTime();}finally{try{mm.release();}catch(Exception ignored){}}}
            if(bitmap==null&&item.group.equals("Photos")){android.graphics.BitmapFactory.Options opt=new android.graphics.BitmapFactory.Options();opt.inJustDecodeBounds=true;try(InputStream in=getContentResolver().openInputStream(uri)){android.graphics.BitmapFactory.decodeStream(in,null,opt);}opt.inSampleSize=1;while(opt.outWidth/opt.inSampleSize>640||opt.outHeight/opt.inSampleSize>640)opt.inSampleSize*=2;opt.inJustDecodeBounds=false;try(InputStream in=getContentResolver().openInputStream(uri)){bitmap=android.graphics.BitmapFactory.decodeStream(in,null,opt);}}
            if(bitmap==null)return null;int w=bitmap.getWidth(),h=bitmap.getHeight();float scale=Math.min(1f,320f/Math.max(w,h));if(scale<1){android.graphics.Bitmap small=android.graphics.Bitmap.createScaledBitmap(bitmap,Math.max(1,(int)(w*scale)),Math.max(1,(int)(h*scale)),true);if(small!=bitmap)bitmap.recycle();bitmap=small;}ByteArrayOutputStream out=new ByteArrayOutputStream();bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG,82,out);return out.toByteArray();
        }catch(Exception e){return null;}finally{if(bitmap!=null)bitmap.recycle();}
    }
    InputStream open(MediaServer.Item item,long offset)throws IOException{
        ParcelFileDescriptor p=getContentResolver().openFileDescriptor(Uri.parse(item.uri),"r");if(p==null)throw new IOException("File unavailable");
        ParcelFileDescriptor.AutoCloseInputStream in=new ParcelFileDescriptor.AutoCloseInputStream(p);
        try{if(offset>0){try{in.getChannel().position(offset);}catch(IOException e){long rest=offset;while(rest>0){long n=in.skip(rest);if(n<=0){if(in.read()<0)throw new EOFException();n=1;}rest-=n;}}}return in;}catch(Exception e){in.close();throw new IOException(e);}
    }
    void scan(){if(stopping||server==null)return;scanning=true;scanMessage="Scanning selected folders…";List<MediaServer.Item> results=new ArrayList<>();Set<String> seen=new HashSet<>();skipped=0;
        for(String folder:folders(this)){if(stopping)break;try{Uri tree=Uri.parse(folder);walk(tree,DocumentsContract.getTreeDocumentId(tree),displayFolder(folder),results,seen,0);}catch(Exception e){skipped++;}}
        if(getSharedPreferences("media",0).getBoolean("dedupe",false))results=dedupe(results);
        results.sort(Comparator.comparing(i->i.name.toLowerCase(Locale.ROOT)));if(!stopping&&server!=null){server.setItems(results);scanMessage=results.size()+" files shared"+(skipped>0?" · "+skipped+" inaccessible/unknown-size entries":"");getSystemService(NotificationManager.class).notify(81,notification(scanMessage+" · "+server.base));}scanning=false;
    }
    List<MediaServer.Item> dedupe(List<MediaServer.Item> input){
        Map<Long,Integer> counts=new HashMap<>();for(MediaServer.Item item:input)counts.merge(item.size,1,Integer::sum);Set<String> digests=new HashSet<>();List<MediaServer.Item> output=new ArrayList<>();
        for(MediaServer.Item i:input){if(stopping)break;if(counts.get(i.size)<2){output.add(i);continue;}try(InputStream in=open(i,0)){MessageDigest digest=MessageDigest.getInstance("SHA-256");byte[] buf=new byte[65536];int n;while(!stopping&&(n=in.read(buf))!=-1)digest.update(buf,0,n);String key=Arrays.toString(digest.digest());if(digests.add(key))output.add(i);}catch(Exception e){output.add(i);}}return output;
    }
    void walk(Uri tree,String doc,String folder,List<MediaServer.Item> results,Set<String> seen,int depth){
        if(stopping||depth>64||results.size()>=50000)return;
        Uri children=DocumentsContract.buildChildDocumentsUriUsingTree(tree,doc);
        String[] cols={DocumentsContract.Document.COLUMN_DOCUMENT_ID,DocumentsContract.Document.COLUMN_DISPLAY_NAME,DocumentsContract.Document.COLUMN_MIME_TYPE,DocumentsContract.Document.COLUMN_SIZE};
        try(Cursor c=getContentResolver().query(children,cols,null,null,null)){if(c==null){skipped++;return;}while(!stopping&&c.moveToNext()&&results.size()<50000){
            String id=c.getString(0),name=c.getString(1),mime=c.getString(2);if(id==null||name==null||name.startsWith("."))continue;
            Uri uri=DocumentsContract.buildDocumentUriUsingTree(tree,id);String key=uri.getAuthority()+":"+id;
            if(!seen.add(key))continue;
            if(DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)){walk(tree,id,folder+"/"+name,results,seen,depth+1);continue;}
            String ext=name.contains(".")?name.substring(name.lastIndexOf('.')+1).toLowerCase(Locale.ROOT):"";
            // Providers frequently report application/octet-stream or nonstandard types.
            String mapped=extension(ext);if(mapped!=null)mime=mapped;
            if(mime==null||(!mime.equals("application/pdf")&&!mime.matches("(video|audio|image)/[A-Za-z0-9.+_-]+")))continue;
            // Only conventional raster photos; never expose HTML or active SVG through browser.
            if(mime.startsWith("image/")&&!Arrays.asList("image/jpeg","image/png","image/gif","image/webp","image/bmp","image/heic","image/heif","image/tiff").contains(mime))continue;
            long size=c.isNull(3)?-1:c.getLong(3);if(size<0){skipped++;continue;}
            String group=mime.startsWith("video/")?"Videos":mime.startsWith("audio/")?"Music":mime.equals("application/pdf")?"Documents":"Photos";
            results.add(new MediaServer.Item(hash(key),name,mime,uri.toString(),group,folder,size));
        }}catch(Exception e){skipped++;}
    }
    static String extension(String e){return switch(e){
        case "pdf"->"application/pdf";case "mp4","m4v"->"video/mp4";case "mkv"->"video/x-matroska";case "avi"->"video/x-msvideo";case "mov"->"video/quicktime";case "mpeg","mpg"->"video/mpeg";case "ts","m2ts"->"video/mp2t";case "webm"->"video/webm";case "3gp"->"video/3gpp";case "wmv"->"video/x-ms-wmv";case "mp3"->"audio/mpeg";case "m4a"->"audio/mp4";case "aac"->"audio/aac";case "wav"->"audio/wav";case "flac"->"audio/flac";case "ogg","oga"->"audio/ogg";case "wma"->"audio/x-ms-wma";case "jpg","jpeg"->"image/jpeg";case "png"->"image/png";case "gif"->"image/gif";case "webp"->"image/webp";case "bmp"->"image/bmp";case "heic"->"image/heic";default->null;};}
    static String hash(String v){try{byte[] b=MessageDigest.getInstance("SHA-256").digest(v.getBytes(java.nio.charset.StandardCharsets.UTF_8));StringBuilder s=new StringBuilder();for(byte x:b)s.append(String.format(Locale.ROOT,"%02x",x&255));return s.toString();}catch(Exception ex){throw new IllegalStateException(ex);}}
    @Override public void onDestroy(){stopping=true;main.removeCallbacksAndMessages(null);if(server!=null)server.close();worker.shutdownNow();if(multicast!=null&&multicast.isHeld())multicast.release();if(wifi!=null&&wifi.isHeld())wifi.release();if(wake!=null&&wake.isHeld())wake.release();stopForeground(true);instance=null;if(status.equals("Server running")||status.equals("Checking Wi-Fi…"))status="Server stopped";super.onDestroy();}
    @Override public IBinder onBind(Intent i){return null;}
}
