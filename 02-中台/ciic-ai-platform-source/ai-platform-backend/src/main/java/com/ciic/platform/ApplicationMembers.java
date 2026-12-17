package com.ciic.platform;

import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ApplicationMembers {
    private final JdbcTemplate db;
    private final ResourceAccess access;
    ApplicationMembers(JdbcTemplate db,ResourceAccess access){this.db=db;this.access=access;}
    public List<Map<String,Object>> list(String actor,String app) {
        access.requireView(actor,app);
        return db.queryForList("""
            SELECT m.user_id AS userId, u.username, 'COLLABORATOR' AS relationship
            FROM application_member m LEFT JOIN platform_user u ON u.id=m.user_id
            WHERE m.app_id=? ORDER BY u.username,m.user_id
            """,app);
    }
    @Transactional public void addByUsername(String actor,String app,String username,long version) {
        access.requireMemberManagement(actor,app);
        var users=db.queryForList("SELECT id FROM platform_user WHERE username=? AND status='ACTIVE'",username.strip());
        if(users.isEmpty())throw new ApiException(422,"UNKNOWN_USER","找不到可添加的账号，请核对登录账号");
        set(actor,app,(String)users.getFirst().get("id"),version,true);
    }
    @Transactional public void set(String actor,String app,String user,long version,boolean present) {
        // The same application row serializes membership changes and other versioned mutations.
        var rows=db.queryForList("SELECT owner_id,version FROM application WHERE id=? FOR UPDATE",app);
        if(rows.isEmpty())throw new ApiException(404,"NOT_FOUND","应用不存在");
        access.requireMemberManagement(actor,app);
        if(((Number)rows.getFirst().get("version")).longValue()!=version)
            throw new ApiException(409,"VERSION_CONFLICT","应用版本已变化");
        if(Objects.equals(rows.getFirst().get("owner_id"),user))throw new ApiException(409,"OWNER_RELATION","负责人不能改为协作者");
        if(present&&db.queryForObject("SELECT COUNT(*) FROM platform_user WHERE id=? AND status='ACTIVE'",Integer.class,user)==0)
            throw new ApiException(422,"UNKNOWN_USER","目标用户不存在或已停用");
        int changed=present?db.update("INSERT IGNORE INTO application_member(app_id,user_id) VALUES(?,?)",app,user)
            :db.update("DELETE FROM application_member WHERE app_id=? AND user_id=?",app,user);
        if(changed>0){
            db.update("UPDATE application SET version=version+1 WHERE id=?",app);
            db.update("INSERT INTO audit_event(id,actor_id,action,resource_id) VALUES(?,?,?,?)",KeyVault.id("audit"),actor,present?"application.member.add":"application.member.remove",app);
        }
    }
}
