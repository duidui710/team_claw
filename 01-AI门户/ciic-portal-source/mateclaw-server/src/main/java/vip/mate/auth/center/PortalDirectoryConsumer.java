package vip.mate.auth.center;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import vip.mate.identityclient.IdentityClient;

/** Application-owned projections and cursor. Network I/O happens before the apply transaction. */
@Service
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name="mateclaw.identity.mode",havingValue="user-center")
public class PortalDirectoryConsumer {
    private final JdbcTemplate jdbc;
    private final IdentityClient client;
    private final ObjectMapper json;
    private final TransactionTemplate transaction;
    private final boolean enabled;
    private final PortalCredentialRevocations revocations;
    private final PortalDirectoryProjector projector;
    public PortalDirectoryConsumer(JdbcTemplate jdbc,IdentityClient client,ObjectMapper json,
            PlatformTransactionManager transactions,PortalCredentialRevocations revocations,PortalDirectoryProjector projector,
            @Value("${mateclaw.identity.sync.enabled:true}") boolean enabled) {
        this.jdbc=jdbc;this.client=client;this.json=json;this.transaction=new TransactionTemplate(transactions);this.enabled=enabled;this.revocations=revocations;this.projector=projector;
    }
    @Scheduled(fixedDelayString="${mateclaw.identity.sync.interval-ms:15000}",initialDelayString="${mateclaw.identity.sync.initial-delay-ms:2000}")
    public void scheduled() {
        if (!enabled) return;
        retry();
    }
    public synchronized void retry() {
        try { synchronizeOnce(); }
        catch (IdentityClient.BaselineRequired e) { resetVisibility(); }
        catch (IdentityClient.Unavailable e) { error(e.getMessage()); }
        catch (RuntimeException e) { error("directory_sync_failed"); }
    }
    public void synchronizeOnce() {
        String cursor=jdbc.queryForObject("SELECT sync_cursor FROM mate_center_sync_state WHERE id=1",String.class);
        if (cursor==null) snapshot();else increment(cursor);
    }
    private void snapshot() {
        JsonNode page=client.snapshot(null,0);
        String snapshot=page.path("snapshotId").asText(),cursor=page.path("cursor").asText();
        if (snapshot.isBlank() || cursor.isBlank()) throw new IdentityClient.Unavailable("invalid_snapshot_response");
        var records=new ArrayList<JsonNode>();int previous=0;
        while (true) {
            if (!page.path("records").isArray() || !cursor.equals(page.path("cursor").asText())
                    || !snapshot.equals(page.path("snapshotId").asText())) throw new IdentityClient.Unavailable("invalid_snapshot_response");
            page.path("records").forEach(records::add);
            if (page.path("nextOffset").isMissingNode() || page.path("nextOffset").isNull()) break;
            int next=page.path("nextOffset").asInt(-1);
            if (next<=previous) throw new IdentityClient.Unavailable("invalid_snapshot_progress");
            previous=next;page=client.snapshot(snapshot,next);
        }
        var states=revocations.states(records.stream().filter(record->"USER".equals(record.path("kind").asText()))
                .map(record->record.path("data").path("id").asText()).distinct().toList());
        transaction.executeWithoutResult(status->{
            String current=jdbc.queryForObject("SELECT sync_cursor FROM mate_center_sync_state WHERE id=1 FOR UPDATE",String.class);
            if (current!=null) return;
            jdbc.update("DELETE FROM mate_center_directory");jdbc.update("DELETE FROM mate_center_consumed_event");
            for (JsonNode record:records) {
                JsonNode data=record.path("data");String kind=record.path("kind").asText();
                save(kind,data.path("id").asText(),data.path(kind.equals("USER")?"stateVersion":"version").asLong(0),data);
            }
            projector.projectAll();
            revocations.apply(states);
            advance(cursor);
        });
    }
    private void increment(String before) {
        JsonNode changes=client.changes(before);
        if (!changes.path("records").isArray() || changes.path("nextCursor").asText().isBlank()) {
            throw new IdentityClient.Unavailable("invalid_changes_response");
        }
        var userIds=new ArrayList<String>();boolean orgChanged=false;
        for (JsonNode event:changes.path("records")) {
            if ("USER".equals(event.path("entityType").asText()) && !"DELETED".equals(event.path("changeType").asText())) userIds.add(event.path("entityId").asText());
            if ("ORG".equals(event.path("entityType").asText())) orgChanged=true;
        }
        var payloads=new HashMap<String,JsonNode>();
        if (!userIds.isEmpty()) for (var user:client.users(userIds.stream().distinct().toList())) payloads.put("USER:"+user.get("id"),json.valueToTree(user));
        if (orgChanged) for (var org:client.organizations()) payloads.put("ORG:"+org.get("id"),json.valueToTree(org));
        var states=revocations.states(java.util.stream.StreamSupport.stream(changes.path("records").spliterator(),false)
                .filter(event->"USER".equals(event.path("entityType").asText())).map(event->event.path("entityId").asText()).distinct().toList());
        transaction.executeWithoutResult(status->{
            String current=jdbc.queryForObject("SELECT sync_cursor FROM mate_center_sync_state WHERE id=1 FOR UPDATE",String.class);
            if (!Objects.equals(before,current)) return; // Another instance already committed this interval.
            for (JsonNode event:changes.path("records")) {
                String eventId=event.path("eventId").asText(),kind=event.path("entityType").asText(),id=event.path("entityId").asText();
                if (jdbc.queryForObject("SELECT count(*) FROM mate_center_consumed_event WHERE event_id=?",Long.class,eventId)>0) continue;
                jdbc.update("INSERT INTO mate_center_consumed_event(event_id,sync_cursor) VALUES (?,?)",eventId,event.path("cursor").asLong());
                JsonNode data=payloads.get(kind+":"+id);
                long version=event.path("entityVersion").asLong();
                if ("DELETED".equals(event.path("changeType").asText()) || data==null) {
                    save(kind,id,version,json.valueToTree(Map.of("id",id,"deleted",true)));
                } else {
                    version=Math.max(version,data.path(kind.equals("USER")?"stateVersion":"version").asLong(0));
                    save(kind,id,version,data);
                }
            }
            projector.projectAll();
            revocations.apply(states);
            advance(changes.path("nextCursor").asText());
        });
    }
    private void save(String kind,String id,long version,JsonNode payload) {
        if (!List.of("USER","ORG").contains(kind) || id.isBlank() || id.length()>36) throw new IdentityClient.Unavailable("invalid_directory_record");
        var rows=jdbc.queryForList("SELECT version FROM mate_center_directory WHERE kind=? AND id=?",Long.class,kind,id);
        if(rows.isEmpty())jdbc.update("INSERT INTO mate_center_directory(kind,id,version,payload) VALUES (?,?,?,?)",kind,id,version,payload.toString());
        else if(rows.getFirst()<=version) {
            JsonNode resolved=payload;
            if(payload.path("deleted").asBoolean(false) && payload.size()<=2) {
                String current=jdbc.queryForObject("SELECT payload FROM mate_center_directory WHERE kind=? AND id=?",String.class,kind,id);
                try {
                    var merged=(com.fasterxml.jackson.databind.node.ObjectNode)json.readTree(current);
                    merged.put("deleted",true);resolved=merged;
                } catch (com.fasterxml.jackson.core.JsonProcessingException e) { throw new IdentityClient.Unavailable("invalid_cached_directory_record"); }
            }
            jdbc.update("UPDATE mate_center_directory SET version=?,payload=? WHERE kind=? AND id=?",version,resolved.toString(),kind,id);
        }
    }

    private void advance(String cursor) { jdbc.update("UPDATE mate_center_sync_state SET sync_cursor=?,last_success=CURRENT_TIMESTAMP,last_error=NULL WHERE id=1",cursor); }
    private void resetVisibility() {
        transaction.executeWithoutResult(status->{
            jdbc.queryForList("SELECT id FROM mate_center_sync_state WHERE id=1 FOR UPDATE");
            jdbc.update("DELETE FROM mate_center_directory");jdbc.update("DELETE FROM mate_center_consumed_event");
            jdbc.update("UPDATE mate_center_sync_state SET sync_cursor=NULL,last_error='directory_baseline_required' WHERE id=1");
            revocations.revokeAllMappedCredentials();
        });
    }
    private void error(String reason) {
        try { jdbc.update("UPDATE mate_center_sync_state SET last_error=? WHERE id=1",reason); }
        catch (org.springframework.dao.DataAccessException ignored) { /* Database health check exposes storage unavailability. */ }
    }
    public Map<String,Object> status() {
        var state=jdbc.queryForMap("SELECT * FROM mate_center_sync_state WHERE id=1");
        state.put("scheduled", enabled);
        state.put("checked_at",java.time.Instant.now());
        return state;
    }
}
