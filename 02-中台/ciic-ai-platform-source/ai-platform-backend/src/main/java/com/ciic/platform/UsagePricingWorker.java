package com.ciic.platform;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.slf4j.LoggerFactory;

@Component
@ConditionalOnProperty(name="platform.pricing.enabled",havingValue="true",matchIfMissing=true)
public class UsagePricingWorker {
 private final UsagePricing pricing;
 UsagePricingWorker(UsagePricing pricing){this.pricing=pricing;}
 @Scheduled(fixedDelayString="${platform.pricing.interval-ms:1000}") public void tick(){
  try{for(int n=0;n<32&&pricing.runOne();n++){} }
  catch(Exception e){LoggerFactory.getLogger(UsagePricingWorker.class).warn("Pricing retry type={}",e.getClass().getSimpleName());}
 }
}
