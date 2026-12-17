package com.ciic.platform;

import com.ciic.platform.storage.*;
import com.aliyun.oss.common.auth.DefaultCredentialProvider;
import org.springframework.boot.SpringApplication;
import org.springframework.context.support.GenericApplicationContext;
import java.net.URI;

/** Isolated executable test harness; production artifacts contain no HTTP test override. */
public final class LocalOssReviewApplication {
 public static void main(String[] args) {
  if(!"18092".equals(System.getenv("SERVER_PORT")) ||
     !System.getenv().getOrDefault("DB_NAME","").matches("ai_platform_oss_review_[a-f0-9]+") ||
     !"aliyun-oss".equals(System.getenv("CONTENT_STORAGE_BACKEND")))
   throw new IllegalArgumentException("Isolated OSS review environment required");
  var application=new SpringApplication(PlatformApplication.class);
  application.addInitializers(context->((GenericApplicationContext)context).registerBean(ObjectTransport.class,
   ()->new AliyunOssTransport(URI.create("http://127.0.0.1:18873"),"fixture-bucket","test-content/",
    new DefaultCredentialProvider(LocalOssFixture.ACCESS,LocalOssFixture.SECRET),true),definition->definition.setDestroyMethodName("close")));
  try {var context=application.run(args);
   if(!(context.getBean(CallContentStore.class) instanceof OssCallContentStore))throw new IllegalStateException("OSS store not active");
   System.out.println("Isolated review backend uses OSS store and real SDK; loopback HTTP is test-only");
  }catch(Exception e){throw new IllegalStateException("Isolated OSS backend launch failed",e);}
 }
}
