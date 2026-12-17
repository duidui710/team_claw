package com.ciic.platform;
import java.io.*;import java.net.*;import java.nio.charset.StandardCharsets;
import org.springframework.beans.factory.annotation.Value;import org.springframework.stereotype.Component;
@Component
class QuotaRedis {
 @Value("${PLATFORM_LIMIT_REDIS_HOST:}") String host="";
 @Value("${PLATFORM_LIMIT_REDIS_DIAL_HOST:}") String dialHost="";@Value("${PLATFORM_LIMIT_REDIS_PORT:6379}") int port=6379;@Value("${PLATFORM_LIMIT_REDIS_PASSWORD:}") String password="";
 static final String PROJECT="local v=redis.call('GET',KEYS[2]); if v and tonumber(v)>tonumber(ARGV[1]) then return 0 end; redis.call('SET',KEYS[1],ARGV[2]);redis.call('SET',KEYS[2],ARGV[1]);return 1";
 Object command(String...args){if(host.isBlank()||password.isBlank())throw unavailable();try(var socket=new Socket(Proxy.NO_PROXY)){socket.connect(new InetSocketAddress(dialHost.isBlank()?host:dialHost,port),500);socket.setSoTimeout(500);var in=new BufferedInputStream(socket.getInputStream());var out=new BufferedOutputStream(socket.getOutputStream());write(out,new String[]{"AUTH",password});read(in);write(out,args);return read(in);}catch(Exception e){throw unavailable();}}
 static ApiException unavailable(){return new ApiException(503,"QUOTA_REDIS_UNAVAILABLE","配额Redis暂不可用");}
 void project(String app,String iface,long version,long balance){String key=TokenQuotaNative.prefix(iface)+app;command("EVAL",PROJECT,"2",key,key+":version",Long.toString(version),Long.toString(balance));}
 Long balance(String app,String iface){Object value=command("GET",TokenQuotaNative.prefix(iface)+app);if(value==null)return null;try{return Long.valueOf(value.toString());}catch(Exception e){throw unavailable();}}
 static void write(OutputStream out,String[]args)throws IOException{out.write(("*"+args.length+"\r\n").getBytes(StandardCharsets.US_ASCII));for(String a:args){byte[]b=a.getBytes(StandardCharsets.UTF_8);out.write(("$"+b.length+"\r\n").getBytes(StandardCharsets.US_ASCII));out.write(b);out.write("\r\n".getBytes(StandardCharsets.US_ASCII));}out.flush();}
 static String line(InputStream in)throws IOException{var b=new ByteArrayOutputStream();for(int n=0;n<4096;n++){int c=in.read();if(c<0)throw new EOFException();if(c==13){if(in.read()!=10)throw new IOException();return b.toString(StandardCharsets.UTF_8);}b.write(c);}throw new IOException();}
 static Object read(InputStream in)throws IOException{int type=in.read();String s=line(in);if(type=='-')throw new IOException("Redis error");if(type=='+')return s;if(type==':')return Long.valueOf(s);if(type=='$'){int size=Integer.parseInt(s);if(size==-1)return null;if(size<0||size>4096)throw new IOException();byte[]b=in.readNBytes(size);if(b.length!=size||in.read()!=13||in.read()!=10)throw new IOException();return new String(b,StandardCharsets.UTF_8);}throw new IOException();}
}
