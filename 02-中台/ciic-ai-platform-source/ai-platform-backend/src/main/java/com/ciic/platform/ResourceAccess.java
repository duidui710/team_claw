package com.ciic.platform;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** One authoritative scope for application, record and secret reads. No client identity headers. */
@Service
public class ResourceAccess {
    public static final String VISIBLE = "EXISTS (SELECT 1 FROM platform_user u WHERE u.id=? AND u.status='ACTIVE' AND (u.role='PLATFORM_ADMIN' OR a.owner_id=u.id OR EXISTS (SELECT 1 FROM application_member m WHERE m.app_id=a.id AND m.user_id=u.id)))";
    static final String MANAGEABLE = "EXISTS (SELECT 1 FROM platform_user u WHERE u.id=? AND u.status='ACTIVE' AND (u.role='PLATFORM_ADMIN' OR a.owner_id=u.id))";
    private final JdbcTemplate db;
    ResourceAccess(JdbcTemplate db) { this.db=db; }
    public boolean isAdmin(String user){return db.queryForObject("SELECT COUNT(*) FROM platform_user WHERE id=? AND status='ACTIVE' AND role='PLATFORM_ADMIN'",Integer.class,user)>0;}
    public void requireView(String user,String app) {
        if(db.queryForObject("SELECT COUNT(*) FROM application a WHERE a.id=? AND "+VISIBLE,Integer.class,app,user)==0)
            throw new ApiException(404,"NOT_FOUND","应用不存在");
    }
    public void requireMemberManagement(String user,String app) {
        requireView(user,app);
        if(db.queryForObject("SELECT COUNT(*) FROM application a WHERE a.id=? AND "+MANAGEABLE,Integer.class,app,user)==0)
            throw new ApiException(403,"FORBIDDEN","只有负责人或平台管理员可管理协作者");
    }
}
