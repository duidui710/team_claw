package com.ciic.platform;

import java.math.*;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import static com.ciic.platform.CapabilityModels.encode;

/** Prices and durable asynchronous calculation, entirely outside gateway forwarding. */
@Service
public final class UsagePricing {
 private final CapabilityCatalog catalog;private final JdbcTemplate db;private final TransactionTemplate tx;
 private final tools.jackson.databind.json.JsonMapper json=tools.jackson.databind.json.JsonMapper.builder().build();
 public record PriceInput(Boolean enabled,String unit,String currency,Long basis,BigDecimal inputPrice,BigDecimal outputPrice,String effectiveAt,BigDecimal cachedInputPrice){
  public PriceInput(Boolean enabled,String unit,String currency,Long basis,BigDecimal inputPrice,BigDecimal outputPrice,String effectiveAt){this(enabled,unit,currency,basis,inputPrice,outputPrice,effectiveAt,null);}
 }
 UsagePricing(CapabilityCatalog catalog){this.catalog=catalog;db=catalog.db;tx=catalog.tx;}
 static void enqueue(JdbcTemplate db,String call){db.update("INSERT INTO usage_cost_work(call_id) VALUES(?) ON DUPLICATE KEY UPDATE next_at=LEAST(next_at,CURRENT_TIMESTAMP(6))",call);}
 private ApiException invalid(){return new ApiException(422,"INVALID_PRICE","价格单位、币种、基数、单价或生效时间无效");}
 private BigDecimal price(BigDecimal n){if(n==null||n.signum()<0||n.scale()>8||n.precision()-n.scale()>20)throw invalid();return n.setScale(8);}
 public Map<String,Object> create(String actor,String cap,long version,String idem,PriceInput input){
  if(input==null||input.enabled()==null||!"TOKENS".equals(input.unit())||input.currency()==null||!input.currency().matches("[A-Z]{3}")||input.basis()==null||input.basis()<1||input.basis()>1_000_000_000L)throw invalid();
  BigDecimal in=price(input.inputPrice()),out=price(input.outputPrice()),cached=input.cachedInputPrice()==null?null:price(input.cachedInputPrice());Instant supplied=null;
  if(input.effectiveAt()!=null)try{supplied=Instant.parse(input.effectiveAt());}catch(Exception e){throw invalid();}
  if(supplied!=null&&(supplied.getNano()%1000!=0||supplied.isBefore(Instant.EPOCH)||supplied.isAfter(Instant.parse("9999-12-31T23:59:59Z"))))throw invalid();
  final Instant effective=supplied;var dimensions=new ArrayList<Object>(Arrays.asList(input.enabled(),"TOKENS",input.currency(),input.basis(),in,out,effective==null?null:effective.toString()));if(cached!=null)dimensions.add(cached);String digest=catalog.vault.fingerprint(encode(dimensions));
  return tx.execute(s->{
   catalog.actorLock(actor);var capability=catalog.owned(actor,cap,true);String old=catalog.replay(actor,"price.create:"+cap,idem,digest);if(old!=null)return get(old);
   catalog.expected(capability,version);catalog.idle(capability);
   Timestamp now=db.queryForObject("SELECT CURRENT_TIMESTAMP(6)",Timestamp.class);Timestamp when=effective==null?now:Timestamp.from(effective);if(when.before(now))throw new ApiException(422,"RETROACTIVE_PRICE","价格生效时间不能追溯历史");
   if(db.queryForObject("SELECT COUNT(*) FROM price_version WHERE capability_id=? AND effective_at=?",Integer.class,cap,when)>0)throw new ApiException(409,"PRICE_TIME_CONFLICT","已有相同生效时间的价格版本");
   String id=KeyVault.id("price");db.update("INSERT INTO price_version(id,capability_id,effective_at,enabled,unit,currency,basis,input_price,output_price,cached_input_price) VALUES(?,?,?,?,?,?,?,?,?,?)",id,cap,when,input.enabled(),"TOKENS",input.currency(),input.basis(),in,out,cached);
   db.update("UPDATE capability SET version=version+1 WHERE id=?",cap);catalog.remember(actor,"price.create:"+cap,idem,digest,id);catalog.audit(actor,"price.create",id);return get(id);
  });
 }
 private Map<String,Object> get(String id){return db.queryForMap("SELECT id AS priceVersionId,capability_id AS capabilityId,effective_at AS effectiveAt,enabled,unit,currency,basis,input_price AS inputPrice,output_price AS outputPrice,cached_input_price AS cachedInputPrice FROM price_version WHERE id=?",id);}
 public List<Map<String,Object>> prices(String actor,String cap){catalog.get(actor,cap);return db.queryForList("SELECT id AS priceVersionId,effective_at AS effectiveAt,enabled,unit,currency,basis,input_price AS inputPrice,output_price AS outputPrice,cached_input_price AS cachedInputPrice FROM price_version WHERE capability_id=? ORDER BY effective_at DESC LIMIT 100",cap);}
 public Map<String,Object> costs(String actor,String call){
  if(db.queryForObject("SELECT COUNT(*) FROM call_record c LEFT JOIN application a ON a.id=c.app_id WHERE c.call_id=? AND "+CallAccess.VISIBLE,Integer.class,call,actor)==0)throw new ApiException(404,"NOT_FOUND","调用不存在");
  var rows=db.queryForList("SELECT calculation_version AS calculationVersion,price_version_id AS priceVersionId,currency,amount,state,estimate_state AS estimateState,estimate_amount AS estimateAmount,reason,created_at AS calculatedAt FROM usage_cost WHERE call_id=? ORDER BY calculation_version DESC LIMIT 101",call);
  return Map.of("items",rows.subList(0,Math.min(100,rows.size())),"truncated",rows.size()>100,"recordLimit",100);
 }
 public boolean runOne(){
  var candidates=db.queryForList("SELECT call_id FROM usage_cost_work WHERE next_at<=CURRENT_TIMESTAMP(6) AND (lease_until IS NULL OR lease_until<CURRENT_TIMESTAMP(6)) ORDER BY next_at,call_id LIMIT 1");if(candidates.isEmpty())return false;
  String call=candidates.getFirst().get("call_id").toString(),token=KeyVault.id("lease");
  if(db.update("UPDATE usage_cost_work SET lease_token=?,lease_until=TIMESTAMPADD(SECOND,30,CURRENT_TIMESTAMP(6)) WHERE call_id=? AND next_at<=CURRENT_TIMESTAMP(6) AND (lease_until IS NULL OR lease_until<CURRENT_TIMESTAMP(6))",token,call)!=1)return false;
  tx.executeWithoutResult(s->{
   var calls=db.queryForList("SELECT app_id,capability_id,source,started_at,http_status,final_received,usage_json FROM call_record WHERE call_id=? FOR UPDATE",call);
   var owned=db.queryForList("SELECT call_id FROM usage_cost_work WHERE call_id=? AND lease_token=? FOR UPDATE",call,token);if(owned.isEmpty())return;
   if(calls.isEmpty()){db.update("DELETE FROM usage_cost_work WHERE call_id=? AND lease_token=?",call,token);return;}
   var record=calls.getFirst();var previous=db.queryForList("SELECT * FROM usage_cost WHERE call_id=? ORDER BY calculation_version DESC LIMIT 1",call);
   Map<String,Object> prior=previous.isEmpty()?null:previous.getFirst();
   // Once a price has been selected, late usage must keep that exact version.
   List<Map<String,Object>> prices;
   if(prior!=null&&prior.get("price_version_id")!=null)prices=db.queryForList("SELECT * FROM price_version WHERE id=?",prior.get("price_version_id"));
   else prices=record.get("capability_id")==null?List.of():db.queryForList("SELECT * FROM price_version WHERE capability_id=? AND effective_at<=? ORDER BY effective_at DESC LIMIT 1",record.get("capability_id"),record.get("started_at"));
   var price=prices.isEmpty()?null:prices.getFirst();String state;BigDecimal amount=null;Map<String,Object> usage=null;
   if(record.get("usage_json")!=null)try{usage=CallUsage.validate(json.readValue(record.get("usage_json").toString(),Map.class));}catch(Exception ignored){}
   boolean trial="TRIAL".equals(record.get("source"));
   if((!trial&&record.get("app_id")==null)||record.get("capability_id")==null)state="PENDING_CONTEXT";
   else if(Boolean.TRUE.equals(record.get("final_received"))&&record.get("http_status") instanceof Number code&&code.intValue()==200&&usage!=null&&"MODEL_NOT_CALLED".equals(usage.get("state"))){state="CACHE_HIT";amount=BigDecimal.ZERO.setScale(8);}
   else if(price==null)state="PENDING_PRICE";
   else if(!Boolean.TRUE.equals(price.get("enabled")))state="DISABLED";
   else if(!Boolean.TRUE.equals(record.get("final_received"))||usage==null||!"MEASURED".equals(usage.get("state"))
       ||usage.get("inputTokens")==null||usage.get("outputTokens")==null)state="PENDING_USAGE";
   else{
    BigDecimal ordinaryPrice=(BigDecimal)price.get("input_price"),cachedPrice=(BigDecimal)price.get("cached_input_price");
    BigDecimal inputTokens=new BigDecimal(usage.get("inputTokens").toString());
    boolean split=cachedPrice!=null&&cachedPrice.compareTo(ordinaryPrice)!=0;
    if(split&&inputTokens.signum()>0&&!"MEASURED".equals(usage.get("cacheState")))state="PENDING_CACHE_USAGE";
    else{
     BigDecimal inputCost=inputTokens.multiply(ordinaryPrice);
     if(split&&inputTokens.signum()>0)inputCost=new BigDecimal(usage.get("uncachedInputTokens").toString()).multiply(ordinaryPrice).add(new BigDecimal(usage.get("cachedInputTokens").toString()).multiply(cachedPrice));
     amount=inputCost.add(new BigDecimal(usage.get("outputTokens").toString()).multiply((BigDecimal)price.get("output_price"))).divide(new BigDecimal(price.get("basis").toString()),8,RoundingMode.HALF_UP);
     state=amount.precision()-amount.scale()>20?"CALCULATION_OVERFLOW":"CALCULATED";if(!state.equals("CALCULATED"))amount=null;
    }
   }
   String estimateState=trial?state:null;BigDecimal estimateAmount=trial?amount:null;
   if(trial){state="EXCLUDED_TRIAL";amount=null;}
   String priceId=price==null?null:price.get("id").toString(),currency=price==null?null:price.get("currency").toString();String fingerprint=catalog.vault.fingerprint(encode(Arrays.asList(state,priceId,currency,amount,usage,estimateState,estimateAmount)));
   if(prior==null||!fingerprint.equals(prior.get("fact_digest"))){int version=prior==null?1:((Number)prior.get("calculation_version")).intValue()+1;
    db.update("INSERT INTO usage_cost(call_id,calculation_version,price_version_id,currency,amount,state,fact_digest,usage_json,reason,estimate_state,estimate_amount) VALUES(?,?,?,?,?,?,?,?,?,?,?)",call,version,priceId,currency,amount,state,fingerprint,usage==null?null:encode(usage),prior==null?"INITIAL":"FACT_AVAILABLE",estimateState,estimateAmount);
   }
   // Pending is a persisted result, not an error. A new trusted fact enqueues it again.
   db.update("DELETE FROM usage_cost_work WHERE call_id=? AND lease_token=?",call,token);
  });return true;
 }
}
