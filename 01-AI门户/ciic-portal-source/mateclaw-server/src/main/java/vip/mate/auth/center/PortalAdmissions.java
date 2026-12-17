package vip.mate.auth.center;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import vip.mate.auth.model.UserEntity;
import vip.mate.auth.repository.UserMapper;
import vip.mate.identityclient.IdentityClient;

/** Application access only. Cannot link an existing account or grant a business role. */
@Service
@ConditionalOnProperty(name="mateclaw.identity.mode",havingValue="user-center")
public class PortalAdmissions {
    public static final class Rejected extends RuntimeException {
        private final int status;
        Rejected(int status,String message){super(message);this.status=status;}
        public int status(){return status;}
    }
    private final JdbcTemplate jdbc;private final UserMapper users;
    private final IdentityClient directory;private final PortalCredentialRevocations revocations;
    private final TransactionTemplate transaction;
    public PortalAdmissions(JdbcTemplate jdbc,UserMapper users,IdentityClient directory,
            PortalCredentialRevocations revocations,PlatformTransactionManager transactions) {
        this.jdbc=jdbc;this.users=users;this.directory=directory;this.revocations=revocations;
        this.transaction=new TransactionTemplate(transactions);
    }
    public Map<String,Object> list(Authentication actor,String after,int limit) {
        administrator(actor);
        if(limit<1 || limit>100)throw new Rejected(400,"limit 必须在 1 至 100 之间");
        String cursor=after==null || after.isBlank()?"":subject(after);
        var records=jdbc.query("SELECT center_user_id,user_id,admitted,initialized FROM mate_center_identity WHERE center_user_id>? ORDER BY center_user_id LIMIT ?",
                (row,n)->view(row.getString(1),row.getObject(2,Long.class),row.getBoolean(3),row.getBoolean(4)),cursor,limit+1);
        boolean more=records.size()>limit;var items=more?records.subList(0,limit):records;
        Map<String,Object> result=new LinkedHashMap<>();result.put("items",items);
        result.put("nextAfter",more?items.getLast().get("centerUserId"):null);return result;
    }
    public Map<String,Object> set(Authentication actor,String rawSubject,Boolean admitted) {
        UserEntity initial=administrator(actor);String id=subject(rawSubject);
        if(admitted==null)throw new Rejected(400,"必须明确指定 admitted");
        if(admitted && !directory.state(id,true).effective())throw new Rejected(409,"目标身份无效或不在门户授权目录范围内");
        return transaction.execute(status->{
            jdbc.queryForList("SELECT id FROM mate_center_admission_lock WHERE id=1 FOR UPDATE");
            // Recheck application privilege after waiting for the write lock.
            UserEntity current=administrator(actor);
            if(!current.getId().equals(initial.getId()))throw new Rejected(403,"管理员身份发生变化");
            var rows=jdbc.queryForList("SELECT user_id,admitted,initialized FROM mate_center_identity WHERE center_user_id=? FOR UPDATE",id);
            Object value=rows.isEmpty()?null:rows.getFirst().get("user_id");
            Long local=value==null?null:((Number)value).longValue();
            boolean initialized=!rows.isEmpty() && Boolean.TRUE.equals(rows.getFirst().get("initialized"));
            if(!admitted && current.getId().equals(local))throw new Rejected(409,"不能在此撤销当前管理员自己的门户资格");
            if(!rows.isEmpty() && admitted.equals(rows.getFirst().get("admitted")))return view(id,local,admitted,initialized);
            if(rows.isEmpty())jdbc.update("INSERT INTO mate_center_identity(center_user_id,admitted,initialized) VALUES (?,?,false)",id,admitted);
            else jdbc.update("UPDATE mate_center_identity SET admitted=? WHERE center_user_id=?",admitted,id);
            if(!admitted)revocations.apply(List.of(new IdentityClient.IdentityState(id,false,-1,-1)));
            jdbc.update("INSERT INTO mate_center_admission_audit(id,actor_user_id,center_user_id,admitted) VALUES (?,?,?,?)",
                    UUID.randomUUID().toString(),current.getId(),id,admitted);
            return view(id,local,admitted,initialized);
        });
    }
    private UserEntity administrator(Authentication auth) {
        if(auth==null || !auth.isAuthenticated())throw new Rejected(403,"需要门户管理员权限");
        var rows=jdbc.queryForList("SELECT id FROM mate_user WHERE username=? AND enabled=true AND deleted=0",Long.class,auth.getName());
        UserEntity actor=rows.size()==1?users.selectById(rows.getFirst()):null;
        if(actor==null || !"admin".equalsIgnoreCase(actor.getRole()))throw new Rejected(403,"需要门户管理员权限");
        return actor;
    }
    private static String subject(String value) {
        try {
            String id=UUID.fromString(value).toString();
            if(!id.equalsIgnoreCase(value))throw new IllegalArgumentException();return id;
        }catch(RuntimeException error){throw new Rejected(400,"中心用户 ID 必须是完整 UUID");}
    }
    private static Map<String,Object> view(String id,Long local,boolean admitted,boolean initialized) {
        Map<String,Object> result=new LinkedHashMap<>();result.put("centerUserId",id);
        result.put("userId",local==null?null:local.toString());result.put("admitted",admitted);result.put("initialized",initialized);return result;
    }
}
