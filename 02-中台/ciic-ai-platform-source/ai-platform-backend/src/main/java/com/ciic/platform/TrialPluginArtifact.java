package com.ciic.platform;
import java.net.*;import java.net.http.*;import java.nio.file.*;import java.io.*;import java.security.*;import java.time.*;import java.util.*;
/** Control plane only. Validate before writing any listener resource; not a runtime-health claim. */
final class TrialPluginArtifact {
 static final int MAX=8*1024*1024;
 void verify(String value){verify(value,null);}
 void verify(String value,String capability){
  String stage="URL";
  try{
   URI uri=URI.create(value);String path=uri.getPath();if(!Set.of("http","https","file").contains(uri.getScheme())||uri.getUserInfo()!=null||uri.getQuery()!=null||uri.getFragment()!=null||path==null||!path.matches("/[^?#]*[a-f0-9]{64}\\.wasm")||Arrays.asList(path.split("/")).contains(".."))throw new IOException();
   stage="DOWNLOAD";byte[] bytes;
   if("file".equals(uri.getScheme())){try(var in=Files.newInputStream(Path.of(uri))){bytes=in.readNBytes(MAX+1);}}
   else{var source=desktopDownload(uri,"true".equals(System.getenv("PLATFORM_DESKTOP_ARTIFACT_LOOPBACK")));var client=HttpClient.newBuilder().proxy(new ProxySelector(){public List<Proxy> select(URI uri){return List.of(Proxy.NO_PROXY);}public void connectFailed(URI uri,SocketAddress address,IOException failure){}}).connectTimeout(Duration.ofSeconds(2)).followRedirects(HttpClient.Redirect.NEVER).build();var response=client.send(HttpRequest.newBuilder(source).timeout(Duration.ofSeconds(5)).GET().build(),HttpResponse.BodyHandlers.ofInputStream());try(var in=response.body()){if(response.statusCode()!=200)throw new IOException();bytes=in.readNBytes(MAX+1);}}
   stage="ABI";validate(bytes,path.substring(path.length()-69,path.length()-5));if(capability!=null){stage="CAPABILITY";for(String required:capability.split(",",-1))validateCapability(bytes,required);}
  }catch(Exception e){org.slf4j.LoggerFactory.getLogger(TrialPluginArtifact.class).warn("Artifact validation failed stage={} type={}",stage,e.getClass().getSimpleName());if(e instanceof InterruptedException)Thread.currentThread().interrupt();throw new ApiException(503,"TRIAL_PLUGIN_INVALID","试用采集文件尚未通过固定摘要/ABI校验");}
 }
 // Docker and the host reach the same content-addressed desktop store differently.
 // Do not replace the JVM's DNS or rewrite arbitrary artifact URLs.
 static URI desktopDownload(URI uri,boolean enabled){
  String path=uri.getRawPath();
  if(enabled&&"http".equals(uri.getScheme())&&"host.docker.internal:18971".equals(uri.getRawAuthority())
      &&path!=null&&path.matches("/[a-f0-9]{64}\\.wasm")&&uri.getRawQuery()==null&&uri.getRawFragment()==null)
   return URI.create("http://127.0.0.1:18971"+path);
  return uri;
 }
 static void validate(byte[] data,String expected)throws Exception{
  if(data.length>MAX||data.length<8||!Arrays.equals(Arrays.copyOf(data,8),new byte[]{0,97,115,109,1,0,0,0})||!HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data)).equals(expected))throw new IOException();
  var exports=new HashSet<String>();var cursor=new Cursor(data,8,data.length);
  while(cursor.pos<cursor.end){int section=cursor.byteValue(),size=cursor.number();int end=Math.addExact(cursor.pos,size);if(end>cursor.end)throw new IOException();
   if(section==7){var c=new Cursor(data,cursor.pos,end);int count=c.number();if(count>2048)throw new IOException();for(int i=0;i<count;i++){int length=c.number();if(length>256||c.pos+length>c.end)throw new IOException();String name=new String(data,c.pos,length,java.nio.charset.StandardCharsets.UTF_8);c.pos+=length;int kind=c.byteValue();c.number();if(kind==0)exports.add(name);}if(c.pos!=c.end)throw new IOException();}
   cursor.pos=end;
  }
  if(!exports.containsAll(Set.of("_initialize","proxy_on_vm_start","proxy_on_configure","proxy_on_request_headers"))||(!exports.contains("proxy_abi_version_0_2_1")&&!exports.contains("proxy_abi_version_0_2_100"))||exports.contains("_start"))throw new IOException();
 }
 static void validateCapability(byte[] data,String expected)throws Exception{
  var cursor=new Cursor(data,8,data.length);boolean found=false;
  while(cursor.pos<cursor.end){int section=cursor.byteValue(),size=cursor.number();int end=Math.addExact(cursor.pos,size);if(end>cursor.end)throw new IOException();
   if(section==0){var c=new Cursor(data,cursor.pos,end);int length=c.number();if(length>256||c.pos+length>c.end)throw new IOException();String name=new String(data,c.pos,length,java.nio.charset.StandardCharsets.UTF_8);c.pos+=length;
    if(name.equals("platform-capabilities")){String value=new String(data,c.pos,c.end-c.pos,java.nio.charset.StandardCharsets.UTF_8);if(value.length()>256||!value.matches("[a-z][a-z0-9-]+(?:,[a-z][a-z0-9-]+)*"))throw new IOException();if(Arrays.asList(value.split(",")).contains(expected))found=true;}}
   cursor.pos=end;
  }
  if(!found)throw new IOException();
 }
 static final class Cursor {final byte[] data;int pos;final int end;Cursor(byte[] d,int p,int e){data=d;pos=p;end=e;}int byteValue()throws IOException{if(pos>=end)throw new IOException();return data[pos++]&255;}int number()throws IOException{long n=0;for(int i=0;i<5;i++){int b=byteValue();n|=(long)(b&127)<<(7*i);if((b&128)==0){if(n>Integer.MAX_VALUE)throw new IOException();return (int)n;}}throw new IOException();}}
}
