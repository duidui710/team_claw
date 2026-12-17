package vip.mate.auth.center;

import jakarta.annotation.PreDestroy;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** Each instance checks its own open streams, including idle sockets. No shared in-memory revocation assumption. */
@Service
@ConditionalOnProperty(name="mateclaw.identity.mode",havingValue="user-center")
public class PortalLiveConnections {
    private record Live(PortalConnectionCredentials.Credential credential,Runnable close) {}
    private final ConcurrentHashMap<String,Live> live=new ConcurrentHashMap<>();
    private final ExecutorService checks=Executors.newVirtualThreadPerTaskExecutor();
    private final PortalConnectionCredentials credentials;
    public PortalLiveConnections(PortalConnectionCredentials credentials){this.credentials=credentials;}
    public String track(PortalConnectionCredentials.Credential credential,Runnable close) {
        credentials.require(credential);
        if(live.size()>=5000) throw new vip.mate.identityclient.IdentityClient.Unavailable("connection_limit");
        String id=UUID.randomUUID().toString();live.put(id,new Live(credential,close));return id;
    }
    public void forget(String id){if(id!=null)live.remove(id);}
    @Scheduled(fixedDelayString="${mateclaw.identity.connection-check-ms:15000}")
    public void recheck() {
        var entries=new ArrayList<>(live.entrySet());
        if(entries.isEmpty()) return;
        var tasks=new ArrayList<java.util.concurrent.Callable<Boolean>>();
        for(var entry:entries) tasks.add(()->{try{credentials.require(entry.getValue().credential());return true;}catch(RuntimeException e){return false;}});
        try {
            var results=checks.invokeAll(tasks,5,TimeUnit.SECONDS);
            for(int i=0;i<entries.size();i++){
                boolean valid=false;
                try{valid=!results.get(i).isCancelled() && results.get(i).get();}catch(Exception ignored){}
                if(!valid) close(entries.get(i).getKey());
            }
        }catch(InterruptedException e){Thread.currentThread().interrupt();for(var entry:entries)close(entry.getKey());}
    }
    private void close(String id){var item=live.remove(id);if(item!=null)try{item.close().run();}catch(RuntimeException ignored){}}
    @PreDestroy public void shutdown(){for(var id:live.keySet())close(id);checks.shutdownNow();}
}
