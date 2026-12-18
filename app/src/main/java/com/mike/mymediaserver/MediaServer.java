package com.mike.mymediaserver;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.*;

final class MediaServer implements Closeable {
    static final String CD="urn:schemas-upnp-org:service:ContentDirectory:1", CM="urn:schemas-upnp-org:service:ConnectionManager:1", DEVICE="urn:schemas-upnp-org:device:MediaServer:1";
    static final String FEATURES="DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000";
    static final class Item {
        final String id,name,mime,uri,group,folder; final long size;
        Item(String id,String name,String mime,String uri,String group,String folder,long size){this.id=id;this.name=name;this.mime=mime;this.uri=uri;this.group=group;this.folder=folder;this.size=size;}
    }
    interface Source { InputStream open(Item item,long offset) throws IOException; }
    static final class Device { volatile long seen; volatile String agent="", file=""; }
    final ConcurrentHashMap<String,Device> devices=new ConcurrentHashMap<>();
    volatile List<Item> items=Collections.emptyList(); volatile int update=1;
    final InetAddress address; final NetworkInterface iface; final int prefix; final String uuid; final Source source;
    final ThreadPoolExecutor pool=new ThreadPoolExecutor(0,24,45,TimeUnit.SECONDS,new SynchronousQueue<>());
    final Set<Socket> sockets=ConcurrentHashMap.newKeySet();
    volatile boolean running; volatile String discovery="Starting"; ServerSocket http; MulticastSocket ssdp; String base;
    MediaServer(InetAddress addr,NetworkInterface iface,int prefix,String uuid,Source src){address=addr;this.iface=iface;this.prefix=prefix;this.uuid="uuid:"+uuid;source=src;}
    void setItems(List<Item> next){items=Collections.unmodifiableList(new ArrayList<>(next));update++;}
    void start() throws IOException {
        http=new ServerSocket(); http.setReuseAddress(true);
        try{http.bind(new InetSocketAddress(address,8192));}catch(IOException ex){http.close();http=new ServerSocket();http.bind(new InetSocketAddress(address,0));}
        base="http://"+address.getHostAddress()+":"+http.getLocalPort();
        running=true; new Thread(this::accept,"http").start();new Thread(this::discover,"ssdp").start();
    }
    boolean allowed(InetAddress peer){
        byte[] a=address.getAddress(), b=peer.getAddress(); if(a.length!=4||b.length!=4||prefix<1||prefix>32)return false;
        for(int i=0;i<prefix;i++)if(((a[i/8]^b[i/8])&(128>>(i%8)))!=0)return false;return true;
    }
    void accept(){while(running)try{Socket s=http.accept();if(!allowed(s.getInetAddress())){s.close();continue;}sockets.add(s);try{pool.execute(()->handle(s));}catch(RejectedExecutionException e){sockets.remove(s);s.close();}}catch(IOException e){if(running)discovery="HTTP listener error";}}
    String[] targets(){return new String[]{"upnp:rootdevice",uuid,DEVICE,CD,CM};}
    String usn(String target){return target.equals(uuid)?uuid:uuid+"::"+target;}
    void discover(){
        try{
            InetAddress group=InetAddress.getByName("239.255.255.250");
            MulticastSocket m=new MulticastSocket(null);ssdp=m;if(!running){m.close();return;}m.setReuseAddress(true);m.bind(new InetSocketAddress(1900));m.setNetworkInterface(iface);m.setTimeToLive(2);m.joinGroup(new InetSocketAddress(group,1900),iface);m.setSoTimeout(1000);discovery="Advertising on Wi-Fi";
            long next=0;
            while(running){
                if(System.currentTimeMillis()>=next){announce("ssdp:alive");next=System.currentTimeMillis()+60_000;}
                try{
                    byte[] buf=new byte[8192];DatagramPacket packet=new DatagramPacket(buf,buf.length);m.receive(packet);
                    if(!allowed(packet.getAddress()))continue;
                    String msg=new String(buf,0,packet.getLength(),StandardCharsets.US_ASCII);if(!msg.toUpperCase(Locale.ROOT).startsWith("M-SEARCH "))continue;
                    Map<String,String> h=headers(msg);String st=h.getOrDefault("st","");if(!h.getOrDefault("man","").toLowerCase(Locale.ROOT).contains("ssdp:discover"))continue;
                    for(String t:targets())if(st.equalsIgnoreCase("ssdp:all")||st.equalsIgnoreCase(t)){
                        String r="HTTP/1.1 200 OK\r\nCACHE-CONTROL: max-age=180\r\nDATE: "+date()+"\r\nEXT:\r\nLOCATION: "+base+"/device.xml\r\nSERVER: Android/1.0 UPnP/1.0 MyMediaServer/1.0\r\nST: "+t+"\r\nUSN: "+usn(t)+"\r\n\r\n";
                        byte[] data=r.getBytes(StandardCharsets.US_ASCII);m.send(new DatagramPacket(data,data.length,packet.getAddress(),packet.getPort()));
                    }
                }catch(SocketTimeoutException ignored){}
            }
        }catch(Exception e){if(running)discovery="DLNA unavailable: "+e.getClass().getSimpleName()+" (browser still available)";}
        finally{if(ssdp!=null)ssdp.close();}
    }
    void announce(String nts){try{if(ssdp==null||ssdp.isClosed())return;InetAddress g=InetAddress.getByName("239.255.255.250");for(String t:targets()){
        String v="NOTIFY * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nCACHE-CONTROL: max-age=180\r\nLOCATION: "+base+"/device.xml\r\nNT: "+t+"\r\nNTS: "+nts+"\r\nSERVER: Android/1.0 UPnP/1.0 MyMediaServer/1.0\r\nUSN: "+usn(t)+"\r\n\r\n";byte[] b=v.getBytes(StandardCharsets.US_ASCII);ssdp.send(new DatagramPacket(b,b.length,g,1900));}}catch(IOException ignored){}}
    static String date(){return java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME.format(java.time.ZonedDateTime.now(java.time.ZoneOffset.UTC));}
    static Map<String,String> headers(String msg){Map<String,String> h=new HashMap<>();for(String l:msg.split("\r?\n")){int p=l.indexOf(':');if(p>0)h.put(l.substring(0,p).trim().toLowerCase(Locale.ROOT),l.substring(p+1).trim());}return h;}
    static String line(InputStream in,int max)throws IOException{ByteArrayOutputStream b=new ByteArrayOutputStream();for(int i=0;i<max;i++){int c=in.read();if(c<0){if(b.size()==0)return null;break;}if(c==10)return b.toString("ISO-8859-1").replace("\r","");b.write(c);}throw new IOException("long or incomplete line");}
    void handle(Socket s){try(Socket ignored=s){
        s.setSoTimeout(15000);InputStream in=new BufferedInputStream(s.getInputStream());OutputStream out=new BufferedOutputStream(s.getOutputStream());
        String request=line(in,4096);if(request==null)return;String[] p=request.split(" ");if(p.length!=3)return;
        String method=p[0],path=p[1];Map<String,String> h=new HashMap<>();int total=0;while(true){String l=line(in,8192);if(l==null)return;if(l.isEmpty())break;total+=l.length();if(total>32768)return;int c=l.indexOf(':');if(c>0)h.put(l.substring(0,c).trim().toLowerCase(Locale.ROOT),l.substring(c+1).trim());}
        if(path.startsWith("http://"))path=URI.create(path).getRawPath();path=path.split("\\?",2)[0];boolean head=method.equals("HEAD");
        // Refuse cross-origin browser requests; TV clients do not send Origin.
        if((h.containsKey("host")&&!h.get("host").equalsIgnoreCase(base.substring(7))&&!h.get("host").equals(address.getHostAddress()))||(h.containsKey("origin")&&!h.get("origin").equals(base))){send(out,403,"text/plain","Forbidden",head);return;}
        Device d=devices.computeIfAbsent(s.getInetAddress().getHostAddress(),k->new Device());d.seen=System.currentTimeMillis();d.agent=h.getOrDefault("user-agent","Unknown device");
        if(method.equals("POST")&&(path.equals("/cd/control")||path.equals("/cm/control"))){int len=Integer.parseInt(h.getOrDefault("content-length","0"));if(len<1||len>65536){send(out,400,"text/plain","Invalid request",false);return;}byte[] body=new byte[len];new DataInputStream(in).readFully(body);soap(out,path,h,new String(body,StandardCharsets.UTF_8));return;}
        if(!method.equals("GET")&&!head){send(out,405,"text/plain","Method not allowed",false);return;}
        if(path.equals("/")){send(out,200,"text/html; charset=utf-8",web(),head);return;}
        if(path.equals("/device.xml")){send(out,200,"text/xml; charset=utf-8",description(),head);return;}
        if(path.equals("/cd.xml")||path.equals("/cm.xml")){send(out,200,"text/xml; charset=utf-8",scpd(path.equals("/cd.xml")),head);return;}
        if(path.startsWith("/media/")){String id=path.substring(7).split("/",2)[0];for(Item item:items)if(item.id.equals(id)){d.file=item.name;stream(out,item,h,head);return;}}
        send(out,404,"text/plain","Not found",head);
    }catch(Exception ignored){}finally{sockets.remove(s);}}
    static String esc(String s){return s.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;").replace("\"","&quot;").replace("'","&apos;");}
    static void header(OutputStream o,int code,String type,long len,String extra)throws IOException{
        String reason=switch(code){case 200->"OK";case 206->"Partial Content";case 400->"Bad Request";case 403->"Forbidden";case 404->"Not Found";case 405->"Method Not Allowed";case 416->"Range Not Satisfiable";case 500->"Internal Server Error";default->"Error";};
        String h="HTTP/1.1 "+code+" "+reason+"\r\nDate: "+date()+"\r\nServer: Android/1.0 UPnP/1.0 MyMediaServer/1.0\r\nConnection: close\r\nContent-Type: "+type+"\r\nContent-Length: "+len+"\r\nX-Content-Type-Options: nosniff\r\n"+extra+"\r\n";o.write(h.getBytes(StandardCharsets.US_ASCII));
    }
    static void send(OutputStream o,int status,String type,String text,boolean head)throws IOException{byte[] b=text.getBytes(StandardCharsets.UTF_8);header(o,status,type,b.length,"");if(!head)o.write(b);o.flush();}
    static long[] range(String r,long size){
        if(size<0)throw new IllegalArgumentException();if(r==null)return new long[]{0,size-1};if(!r.startsWith("bytes=")||r.contains(",")||size==0)throw new IllegalArgumentException();
        String[] p=r.substring(6).split("-",-1);if(p.length!=2)throw new IllegalArgumentException();long a,b;
        if(p[0].isEmpty()){long n=Long.parseLong(p[1]);if(n<=0)throw new IllegalArgumentException();a=Math.max(0,size-n);b=size-1;}else{a=Long.parseLong(p[0]);b=p[1].isEmpty()?size-1:Math.min(size-1,Long.parseLong(p[1]));}
        if(a<0||a>=size||b<a)throw new IllegalArgumentException();return new long[]{a,b};
    }
    void stream(OutputStream out,Item item,Map<String,String> h,boolean head)throws IOException{
        String r=h.get("range");long[] ab;try{ab=range(r,item.size);}catch(IllegalArgumentException e){header(out,416,"text/plain",0,"Content-Range: bytes */"+item.size+"\r\n");out.flush();return;}
        long a=ab[0],b=ab[1],len=b-a+1;String extra="Accept-Ranges: bytes\r\ntransferMode.dlna.org: Streaming\r\ncontentFeatures.dlna.org: "+FEATURES+"\r\n";
        if(r!=null)extra+="Content-Range: bytes "+a+"-"+b+"/"+item.size+"\r\n";
        if(head){header(out,r==null?200:206,item.mime,len,extra);out.flush();return;}
        try(InputStream input=source.open(item,a)){header(out,r==null?200:206,item.mime,len,extra);byte[] buf=new byte[65536];long remaining=len;while(remaining>0){int n=input.read(buf,0,(int)Math.min(buf.length,remaining));if(n<0)break;out.write(buf,0,n);remaining-=n;}out.flush();}
    }
    String url(Item i){return base+"/media/"+i.id+"/"+i.name.replaceAll("[^a-zA-Z0-9._-]","_");}
    String web(){StringBuilder b=new StringBuilder("<!doctype html><html><head><meta name='viewport' content='width=device-width,initial-scale=1'><meta charset='utf-8'><title>My Media Server</title><style>body{font:17px system-ui;background:#102a36;color:white;max-width:850px;margin:auto;padding:24px}a{color:#61e0cf;display:block;padding:14px;border-bottom:1px solid #34515a;text-decoration:none;overflow-wrap:anywhere}h2{margin-top:32px}small{color:#b7cbd0}</style></head><body><h1>My Media Server</h1><small>Shared from Mike's phone · local network</small>");for(String g:new String[]{"Videos","Music","Photos"}){b.append("<h2>").append(g).append("</h2>");for(Item i:items)if(i.group.equals(g))b.append("<a href='").append(esc(url(i))).append("'>").append(esc(i.name)).append(" <small>").append(esc(i.folder)).append("</small></a>");}return b.append("</body></html>").toString();}
    String description(){return "<?xml version=\"1.0\"?><root xmlns=\"urn:schemas-upnp-org:device-1-0\" xmlns:dlna=\"urn:schemas-dlna-org:device-1-0\"><specVersion><major>1</major><minor>0</minor></specVersion><device><deviceType>"+DEVICE+"</deviceType><friendlyName>My Media Server</friendlyName><manufacturer>My Media Server</manufacturer><modelName>Android Media Server</modelName><modelNumber>1.0</modelNumber><UDN>"+uuid+"</UDN><dlna:X_DLNADOC>DMS-1.50</dlna:X_DLNADOC><serviceList>"+service(CD,"ContentDirectory","cd")+service(CM,"ConnectionManager","cm")+"</serviceList><presentationURL>/</presentationURL></device></root>";}
    static String service(String type,String name,String p){return "<service><serviceType>"+type+"</serviceType><serviceId>urn:upnp-org:serviceId:"+name+"</serviceId><SCPDURL>/"+p+".xml</SCPDURL><controlURL>/"+p+"/control</controlURL><eventSubURL>/"+p+"/event</eventSubURL></service>";}
    // State variable definitions are shared by the SOAP API and service descriptions.
    static final String[][] CDA={{"Browse","ObjectID:ObjectID:i","BrowseFlag:BrowseFlag:i","Filter:Filter:i","StartingIndex:Index:i","RequestedCount:Count:i","SortCriteria:SortCriteria:i","Result:Result:o","NumberReturned:Count:o","TotalMatches:Count:o","UpdateID:UpdateID:o"},{"GetSearchCapabilities","SearchCaps:SearchCapabilities:o"},{"GetSortCapabilities","SortCaps:SortCapabilities:o"},{"GetSystemUpdateID","Id:SystemUpdateID:o"}};
    static final String[][] CMA={{"GetProtocolInfo","Source:SourceProtocolInfo:o","Sink:SinkProtocolInfo:o"},{"GetCurrentConnectionIDs","ConnectionIDs:CurrentConnectionIDs:o"},{"GetCurrentConnectionInfo","ConnectionID:ConnectionID:i","RcsID:RcsID:o","AVTransportID:AVTransportID:o","ProtocolInfo:ProtocolInfo:o","PeerConnectionManager:PeerConnectionManager:o","PeerConnectionID:ConnectionID:o","Direction:Direction:o","Status:ConnectionStatus:o"}};
    static String scpd(boolean cd){StringBuilder a=new StringBuilder("<?xml version=\"1.0\"?><scpd xmlns=\"urn:schemas-upnp-org:service-1-0\"><specVersion><major>1</major><minor>0</minor></specVersion><actionList>"); Set<String> states=new LinkedHashSet<>();
        for(String[] action:cd?CDA:CMA){a.append("<action><name>").append(action[0]).append("</name><argumentList>");for(int i=1;i<action.length;i++){String[] s=action[i].split(":");states.add(s[1]);a.append("<argument><name>").append(s[0]).append("</name><direction>").append(s[2].equals("i")?"in":"out").append("</direction><relatedStateVariable>").append(var(s[1])).append("</relatedStateVariable></argument>");}a.append("</argumentList></action>");}a.append("</actionList><serviceStateTable>");
        for(String s:states){String type=Arrays.asList("Index","Count","UpdateID","SystemUpdateID").contains(s)?"ui4":Arrays.asList("ConnectionID","RcsID","AVTransportID").contains(s)?"i4":"string";a.append("<stateVariable sendEvents=\"no\"><name>").append(var(s)).append("</name><dataType>").append(type).append("</dataType>");if(s.equals("BrowseFlag"))a.append("<allowedValueList><allowedValue>BrowseMetadata</allowedValue><allowedValue>BrowseDirectChildren</allowedValue></allowedValueList>");a.append("</stateVariable>");}return a.append("</serviceStateTable></scpd>").toString();}
    static String var(String v){return Arrays.asList("SearchCapabilities","SortCapabilities","SystemUpdateID","SourceProtocolInfo","SinkProtocolInfo","CurrentConnectionIDs").contains(v)?v:"A_ARG_TYPE_"+v;}
    static String val(Document d,String name){NodeList n=d.getElementsByTagNameNS("*",name);return n.getLength()==0?"":n.item(0).getTextContent();}
    static String tag(String n,String v){return "<"+n+">"+esc(v)+"</"+n+">";}
    void soap(OutputStream o,String path,Map<String,String> h,String body)throws Exception{
        String action=h.getOrDefault("soapaction","").replace("\"","");int hash=action.lastIndexOf('#');action=hash>=0?action.substring(hash+1):"";
        String type=path.startsWith("/cd")?CD:CM;String r;
        try{
            switch(action){
                case "Browse": {
                    if(!type.equals(CD))throw new IllegalArgumentException();
                    DocumentBuilderFactory f=DocumentBuilderFactory.newInstance();f.setNamespaceAware(true);f.setExpandEntityReferences(false);
                    if(body.toUpperCase(Locale.ROOT).contains("<!DOCTYPE")||body.toUpperCase(Locale.ROOT).contains("<!ENTITY"))throw new IllegalArgumentException();
                    javax.xml.parsers.DocumentBuilder builder=f.newDocumentBuilder();builder.setEntityResolver((publicId,systemId)->{throw new org.xml.sax.SAXException("External entity blocked");});Document d=builder.parse(new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)));
                    String id=val(d,"ObjectID");boolean meta=val(d,"BrowseFlag").equals("BrowseMetadata");int start=Math.max(0,Integer.parseInt(val(d,"StartingIndex"))), count=Math.max(0,Integer.parseInt(val(d,"RequestedCount")));r=browse(id,meta,start,count);break;
                }
                case "GetSearchCapabilities":r=tag("SearchCaps","");break;
                case "GetSortCapabilities":r=tag("SortCaps","");break;
                case "GetSystemUpdateID":r=tag("Id",""+update);break;
                case "GetProtocolInfo":r=tag("Source",protocols())+tag("Sink","");break;
                case "GetCurrentConnectionIDs":r=tag("ConnectionIDs","0");break;
                case "GetCurrentConnectionInfo":r=tag("RcsID","-1")+tag("AVTransportID","-1")+tag("ProtocolInfo","")+tag("PeerConnectionManager","")+tag("PeerConnectionID","-1")+tag("Direction","Output")+tag("Status","OK");break;
                default: fault(o,401,"Invalid Action");return;
            }
        }catch(Exception e){fault(o,701,"No Such Object or invalid arguments");return;}
        send(o,200,"text/xml; charset=utf-8","<?xml version=\"1.0\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body><u:"+action+"Response xmlns:u=\""+type+"\">"+r+"</u:"+action+"Response></s:Body></s:Envelope>",false);
    }
    String protocols(){Set<String> types=new LinkedHashSet<>();for(Item i:items)types.add("http-get:*:"+i.mime+":*");if(types.isEmpty())types.addAll(Arrays.asList("http-get:*:video/mp4:*","http-get:*:audio/mpeg:*","http-get:*:image/jpeg:*"));return String.join(",",types);}
    void fault(OutputStream o,int code,String msg)throws IOException{send(o,500,"text/xml; charset=utf-8","<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\"><s:Body><s:Fault><faultcode>s:Client</faultcode><faultstring>UPnPError</faultstring><detail><UPnPError xmlns=\"urn:schemas-upnp-org:control-1-0\"><errorCode>"+code+"</errorCode><errorDescription>"+esc(msg)+"</errorDescription></UPnPError></detail></s:Fault></s:Body></s:Envelope>",false);}
    static final String[] GROUPS={"Videos","Music","Photos"};
    String browse(String id,boolean meta,int start,int count){
        List<Item> snapshot=items;List<String> nodes=new ArrayList<>();boolean known=id.equals("0")||Arrays.asList(GROUPS).contains(id);
        if(meta&&id.equals("0"))nodes.add(container("0","-1","My Media Server",3));
        else if(id.equals("0"))for(String g:GROUPS)nodes.add(container(g,"0",g,(int)snapshot.stream().filter(i->i.group.equals(g)).count()));
        else if(Arrays.asList(GROUPS).contains(id)){if(meta)nodes.add(container(id,"0",id,(int)snapshot.stream().filter(i->i.group.equals(id)).count()));else for(Item i:snapshot)if(i.group.equals(id))nodes.add(didl(i));}
        else for(Item i:snapshot)if(i.id.equals(id)){known=true;if(meta)nodes.add(didl(i));break;}
        if(!known)throw new IllegalArgumentException("Unknown Object");
        int total=nodes.size(),from=Math.min(start,total),to=count==0?total:(int)Math.min(total,(long)from+count);
        String result="<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" xmlns:dc=\"http://purl.org/dc/elements/1.1/\" xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\">"+String.join("",nodes.subList(from,to))+"</DIDL-Lite>";
        return tag("Result",result)+tag("NumberReturned",""+(to-from))+tag("TotalMatches",""+total)+tag("UpdateID",""+update);
    }
    static String container(String id,String parent,String title,int children){return "<container id=\""+id+"\" parentID=\""+parent+"\" restricted=\"1\" searchable=\"0\" childCount=\""+children+"\">"+tag("dc:title",title)+tag("upnp:class","object.container.storageFolder")+"</container>";}
    String didl(Item i){String cls=i.group.equals("Videos")?"object.item.videoItem":i.group.equals("Music")?"object.item.audioItem.musicTrack":"object.item.imageItem.photo";return "<item id=\""+i.id+"\" parentID=\""+i.group+"\" restricted=\"1\">"+tag("dc:title",i.name)+tag("upnp:class",cls)+"<res protocolInfo=\"http-get:*:"+esc(i.mime)+":"+FEATURES+"\" size=\""+i.size+"\">"+esc(url(i))+"</res></item>";}
    public void close(){running=false;announce("ssdp:byebye");if(ssdp!=null)ssdp.close();try{if(http!=null)http.close();}catch(IOException ignored){}for(Socket s:sockets)try{s.close();}catch(IOException ignored){}pool.shutdownNow();}
}
