package com.mike.mymediaserver;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
public class ServerTest {
  static void check(boolean yes,String what){if(!yes)throw new AssertionError(what);}
  static String request(MediaServer s,String text)throws Exception{
    try(Socket socket=new Socket(s.address,s.http.getLocalPort())){socket.setSoTimeout(5000);socket.getOutputStream().write(text.getBytes(StandardCharsets.UTF_8));socket.getOutputStream().flush();return new String(socket.getInputStream().readAllBytes(),StandardCharsets.UTF_8);}
  }
  static String get(MediaServer s,String method,String path,String extra)throws Exception{return request(s,method+" "+path+" HTTP/1.1\r\nHost: "+s.address.getHostAddress()+":"+s.http.getLocalPort()+"\r\n"+extra+"\r\n");}
  public static void main(String[] args)throws Exception{
    check(Arrays.equals(MediaServer.range("bytes=2-4",10),new long[]{2,4}),"range");
    check(Arrays.equals(MediaServer.range("bytes=-3",10),new long[]{7,9}),"suffix");
    check(Arrays.equals(MediaServer.range("bytes=8-",10),new long[]{8,9}),"open range");
    try{MediaServer.range("bytes=10-",10);throw new AssertionError("invalid range");}catch(IllegalArgumentException expected){}
    InetAddress ip=InetAddress.getByName("127.0.0.1");try(MediaServer s=new MediaServer(ip,NetworkInterface.getByInetAddress(ip),8,"test",(item,offset)->new ByteArrayInputStream("0123456789".getBytes(StandardCharsets.UTF_8),(int)offset,10-(int)offset))){
      s.setItems(List.of(new MediaServer.Item("abc","A & B.mp4","video/mp4","test","Videos","Folder",10)));
      s.start();
      String resp=get(s,"GET","/media/abc/A.mp4","Range: bytes=2-4\r\n");
      check(resp.startsWith("HTTP/1.1 206")&&resp.contains("Content-Range: bytes 2-4/10")&&resp.endsWith("234"),"HTTP partial");
      resp=get(s,"HEAD","/media/abc/A.mp4","");check(resp.contains("Content-Length: 10")&&resp.endsWith("\r\n\r\n"),"HEAD");
      check(get(s,"GET","/media/abc/A.mp4","Range: bytes=10-\r\n").startsWith("HTTP/1.1 416"),"416");
      check(get(s,"GET","/media/not-shared/file","").startsWith("HTTP/1.1 404"),"unknown ID");
      check(get(s,"GET","/","").contains("A &amp; B.mp4"),"browser");
      check(s.browse("0",false,0,0).contains("Folders"),"folder root");
      String fid=MediaServer.folderId("Folders","Folder");
      check(s.browse("Folders",false,0,0).contains(fid),"folder listing");
      check(s.browse(fid,false,0,0).contains(fid+".abc"),"folder file");
      check(s.browse(fid+".abc",true,0,0).contains("A &amp;amp; B.mp4"),"folder file metadata");
      check(get(s,"GET","/device.xml","").contains("ContentDirectory:1"),"device description");
      String body="<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\"><s:Body><u:Browse xmlns:u=\""+MediaServer.CD+"\"><ObjectID>Videos</ObjectID><BrowseFlag>BrowseDirectChildren</BrowseFlag><Filter>*</Filter><StartingIndex>0</StartingIndex><RequestedCount>0</RequestedCount><SortCriteria/></u:Browse></s:Body></s:Envelope>";
      resp=request(s,"POST /cd/control HTTP/1.1\r\nHost: 127.0.0.1:"+s.http.getLocalPort()+"\r\nSOAPAction: \""+MediaServer.CD+"#Browse\"\r\nContent-Length: "+body.getBytes(StandardCharsets.UTF_8).length+"\r\n\r\n"+body);
      check(resp.startsWith("HTTP/1.1 200")&&resp.contains("NumberReturned>1")&&resp.contains("abc"),"SOAP Browse: "+resp);
      check(!s.allowed(InetAddress.getByName("192.168.1.1")),"subnet restriction");
    }
    System.out.println("PASS: Range, seek, HEAD, 416, selected IDs, browser, UPnP descriptor/Browse, subnet.");
  }
}
