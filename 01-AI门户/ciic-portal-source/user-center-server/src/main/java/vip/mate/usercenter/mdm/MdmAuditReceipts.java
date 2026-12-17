package vip.mate.usercenter.mdm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigInteger;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
class MdmAuditReceipts {
    private final ObjectMapper json;
    private final JdbcTemplate jdbc;

    MdmAuditReceipts(ObjectMapper json, JdbcTemplate jdbc) {
        this.json = json;
        this.jdbc = jdbc;
    }

    record Item(String pkId, String code, String version, String outcome, String evidence, String current) {}

    Object detail(String id) {
        var records = jdbc.queryForList("SELECT kind,results_json FROM uc_mdm_receipt WHERE request_id=?",id);
        if (records.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        var record = records.getFirst();
        JsonNode rows;
        try { rows = json.readTree(record.get("results_json").toString()); }
        catch (com.fasterxml.jackson.core.JsonProcessingException malformed) { rows = null; }
        if (rows == null || !rows.isArray() || rows.isEmpty()) return Map.of("unavailable",true,"rows",List.of());
        var failures = new LinkedHashSet<String>();
        for (var row : rows) {
            if ("0".equals(row.path("status").asText()) && row.path("sourceRecords").size()==1)
                failures.add(row.path("sourceRecords").path(0).path("CODE").asText(""));
        }
        failures.remove("");
        var versions = currentVersions(record.get("kind").toString(), new ArrayList<>(failures));
        var result = new ArrayList<Item>();
        for (var row : rows) {
            var sources = row.path("sourceRecords");
            var single = sources.size()==1;
            var code = single ? sources.path(0).path("CODE").asText("") : "";
            var version = single ? sources.path(0).path("VERSION").asText("") : "";
            String outcome = outcome(row);
            String current = versions.getOrDefault(code,"");
            String evidence = "";
            if (!"1".equals(row.path("status").asText())) {
                evidence = "PENDING";
                if ("0".equals(row.path("status").asText()) && !outcome.equals("PK_CONFLICT")
                        && version.matches("[0-9]{1,19}") && current.matches("[0-9]{1,19}")
                        && new BigInteger(current).compareTo(new BigInteger(version))>0) evidence = "SUPERSEDED";
            }
            result.add(new Item(row.path("pkId").asText(""),code,version,outcome,evidence,current));
        }
        return Map.of("rows",result,"unavailable",false);
    }

    private Map<String,String> currentVersions(String kind,List<String> codes) {
        String table = switch(kind) {
            case "ORGANIZATION" -> "code,source_version FROM uc_org WHERE source_system='mdm:ciic' AND code";
            case "PERSON" -> "person_code,source_version FROM uc_user WHERE source_system='mdm:ciic' AND category='EMPLOYEE' AND person_code";
            default -> "";
        };
        var result = new HashMap<String,String>();
        if (!table.isEmpty()) for (int i=0;i<codes.size();i+=200) {
            var page = codes.subList(i,Math.min(codes.size(),i+200));
            jdbc.query("SELECT "+table+" IN ("+String.join(",", Collections.nCopies(page.size(),"?"))+")",
                    rs -> { if (rs.getString(2)!=null) result.put(rs.getString(1),rs.getString(2)); }, page.toArray());
        }
        return result;
    }

    // Never echo an arbitrary integration error (it may contain the submitted value).
    private static String outcome(JsonNode row) {
        String message = row.path("message").asText("");
        if ("1".equals(row.path("status").asText())) return switch (message) {
            case "CREATED","UPDATED","OLDER_IGNORED","DUPLICATE" -> message;
            default -> "SUCCESS";
        };
        if (!"0".equals(row.path("status").asText())) return "UNKNOWN";
        return switch (message) {
            case "Different content for the same source version" -> "VERSION_CONFLICT";
            case "Conflicting content for duplicate pkId in batch" -> "PK_CONFLICT";
            case "Storage conflict or failure; retry this item" -> "STORAGE";
            default -> message.startsWith("Missing ") ? "MISSING_FIELD" :
                    message.startsWith("Unknown ") ? "UNKNOWN_VALUE" : "FAILED";
        };
    }
}
