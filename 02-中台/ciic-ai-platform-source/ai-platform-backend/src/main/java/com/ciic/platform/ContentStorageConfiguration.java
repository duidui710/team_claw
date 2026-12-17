package com.ciic.platform;

import com.ciic.platform.storage.*;
import com.aliyun.oss.common.auth.DefaultCredentialProvider;
import java.net.URI;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.*;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Configuration(proxyBeanMethods=false)
@ConditionalOnProperty(name="platform.content-storage.backend",havingValue="aliyun-oss")
public class ContentStorageConfiguration {
 @Bean(destroyMethod="close") @ConditionalOnMissingBean(ObjectTransport.class)
 ObjectTransport objectTransport(@Value("${platform.content-storage.endpoint}") String endpoint,
   @Value("${platform.content-storage.bucket}") String bucket,@Value("${platform.content-storage.prefix}") String prefix,
   @Value("${platform.content-storage.access-id}") String accessId,@Value("${platform.content-storage.access-secret}") String secret,
   @Value("${platform.content-storage.security-token:}") String token) {
  if(accessId.isBlank()||secret.isBlank())throw new IllegalArgumentException("OSS credentials required");
  return new AliyunOssTransport(URI.create(endpoint),bucket,prefix,new DefaultCredentialProvider(accessId,secret,token),false);
 }
 @Bean OssCallContentStore ossCallContentStore(JdbcTemplate db,KeyVault vault,ObjectTransport transport,
    PlatformTransactionManager manager,@Value("${platform.content-storage.prefix}") String prefix,
    @Value("${platform.content-storage.staging-limit-bytes:67108864}") long limit) {
  var tx=new TransactionTemplate(manager);tx.setTimeout(15);
  return new OssCallContentStore(db,vault,transport,tx,prefix,limit);
 }
}
