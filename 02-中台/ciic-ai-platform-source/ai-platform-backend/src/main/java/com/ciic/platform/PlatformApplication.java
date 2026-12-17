package com.ciic.platform;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;
@SpringBootApplication @EnableScheduling
public class PlatformApplication {
 public static void main(String[] args) {
  if (args.length > 0 && (LegacyMcpOwnerProcess.MODE.equals(args[0]) || args[0].startsWith(LegacyMcpOwnerProcess.MODE+"="))) {
   LegacyMcpOwnerProcess.run(args);
   return;
  }
  if (args.length > 0 && (RestMcpOwnerProcess.MODE.equals(args[0]) || args[0].startsWith(RestMcpOwnerProcess.MODE+"="))) {
   RestMcpOwnerProcess.run(args);
   return;
  }
  SpringApplication.run(PlatformApplication.class,args);
 }
}
