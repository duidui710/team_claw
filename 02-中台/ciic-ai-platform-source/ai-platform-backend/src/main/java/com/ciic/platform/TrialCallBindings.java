package com.ciic.platform;

import java.time.Instant;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;

/** Immutable trusted identity, created only within consumed-permission transaction. */
final class TrialCallBindings {
    static final String TRANSPORT_PRODUCER = "trial-transport";
    private static final int RECOVERY_BATCH = 250;

    static String sessionKey(KeyVault vault, String user, String iface, String session) {
        if (session == null || session.isEmpty()) return null;
        return vault.fingerprint(CapabilityModels.encode(Arrays.asList(null,"TRIAL",user,iface,session)));
    }

    static void recordAdmission(CapabilityCatalog catalog, TrialPermissions.Admission call, String session) {
        catalog.db.update("""
            INSERT INTO call_record(call_id,producer_id,capability_id,interface_id,source,user_id,session_key,
                started_at,status,metadata_json,capture_state,body_expires_at)
            VALUES(?,'trial-transport',?,?,'TRIAL',?,?,?,'IN_PROGRESS',
                JSON_OBJECT('configurationRevisionId',?,'revisionId',?,'contentPolicy','FULL_ORIGINAL'),
                'MISSING',TIMESTAMPADD(DAY,90,?))
            """,call.callId(),call.capabilityId(),call.interfaceId(),call.userId(),
                sessionKey(catalog.vault,call.userId(),call.interfaceId(),session),
                GrantValidity.sql(Instant.parse(call.startedAt())),call.revisionId(),call.revisionId(),
                GrantValidity.sql(Instant.parse(call.startedAt())));
    }

    static void recordOutcome(JdbcTemplate db, String call, TrialGatewayTransport.Outcome outcome) {
        String status = switch (outcome.state()) {
            case "SUCCEEDED", "UPSTREAM_ERROR", "CANCELLED" -> outcome.state();
            default -> "INCOMPLETE";
        };
        db.update("""
            UPDATE call_record SET status=?,http_status=?,finished_at=CURRENT_TIMESTAMP(6),
                last_event_at=CURRENT_TIMESTAMP(6)
            WHERE call_id=? AND source='TRIAL' AND final_received=FALSE
            """,status,outcome.httpStatus(),call);
    }

    static boolean recoverMissingSummaries(JdbcTemplate db) {
        // The original bindings contain transport outcomes, without historical body or usage facts.
        int added=db.update("""
            INSERT INTO call_record(call_id,producer_id,capability_id,interface_id,source,user_id,
                started_at,status,http_status,metadata_json,capture_state,body_expires_at)
            SELECT b.call_id,'trial-transport',b.capability_id,b.interface_id,'TRIAL',b.user_id,b.started_at,
                CASE WHEN b.transport_state IN ('SUCCEEDED','UPSTREAM_ERROR','CANCELLED')
                     THEN b.transport_state ELSE 'INCOMPLETE' END,
                b.transport_http_status,
                JSON_OBJECT('configurationRevisionId',b.revision_id,'revisionId',b.revision_id,'contentPolicy','FULL_ORIGINAL'),
                'MISSING',TIMESTAMPADD(DAY,90,b.started_at)
            FROM trial_call_binding b LEFT JOIN call_record r ON r.call_id=b.call_id
            WHERE r.call_id IS NULL AND b.transport_state IN
                ('SUCCEEDED','UPSTREAM_ERROR','CANCELLED','RESPONSE_LIMIT','DELIVERY_FAILED','TRANSPORT_FAILED','TIMED_OUT')
            ORDER BY b.started_at,b.call_id LIMIT ?
            ON DUPLICATE KEY UPDATE call_id=call_record.call_id
            """,RECOVERY_BATCH);
        return added<RECOVERY_BATCH;
    }

    static void validate(JdbcTemplate db,CallController.Event event){
        var rows=db.queryForList("SELECT * FROM trial_call_binding WHERE call_id=?",event.callId());
        if(rows.isEmpty()){
            if("TRIAL".equals(event.source()))throw invalid();
            return;
        }
        var binding=rows.getFirst();Instant start;
        try{start=Instant.parse(event.startedAt());}catch(Exception e){throw invalid();}
        if(!"TRIAL".equals(event.source())||event.applicationId()!=null
                ||!Objects.equals(binding.get("user_id"),event.userId())
                ||!Objects.equals(binding.get("capability_id"),event.capabilityId())
                ||!Objects.equals(binding.get("interface_id"),event.interfaceId())
                ||!Objects.equals(GrantValidity.instant(binding.get("started_at")),start)
                ||event.metadata()==null||!Objects.equals(binding.get("revision_id"),event.metadata().get("revisionId"))
                ||!(Objects.equals(event.schemaVersion(),4)||Objects.equals(event.schemaVersion(),5))
                ||!"FULL_ORIGINAL".equals(event.contentPolicy()))throw invalid();
    }
    private static ApiException invalid(){return new ApiException(422,"INVALID_TRIAL_CONTEXT","试用事件必须匹配后端已准入的调用归属");}
    private TrialCallBindings() {}
}
