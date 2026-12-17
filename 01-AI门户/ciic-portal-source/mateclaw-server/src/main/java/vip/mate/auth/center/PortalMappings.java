package vip.mate.auth.center;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vip.mate.auth.model.UserEntity;
import vip.mate.auth.repository.UserMapper;
import vip.mate.workspace.core.model.WorkspaceEntity;
import vip.mate.workspace.core.service.WorkspaceService;

/** Only an explicit admission or imported binding can link a center subject to business data. */
@Service
@ConditionalOnProperty(name="mateclaw.identity.mode",havingValue="user-center")
public class PortalMappings {
    private final JdbcTemplate jdbc;
    private final UserMapper users;
    private final WorkspaceService workspaces;
    public PortalMappings(JdbcTemplate jdbc,UserMapper users,WorkspaceService workspaces) {
        this.jdbc=jdbc;this.users=users;this.workspaces=workspaces;
    }
    public Optional<String> centerId(long userId) {
        return jdbc.queryForList("SELECT center_user_id FROM mate_center_identity WHERE user_id=? AND admitted=true",String.class,userId).stream().findFirst();
    }
    public Optional<UserEntity> current(String centerId) {
        var rows=jdbc.queryForList("SELECT user_id FROM mate_center_identity WHERE center_user_id=? AND admitted=true AND initialized=true",Long.class,centerId);
        if(rows.isEmpty() || rows.getFirst()==null) return Optional.empty();
        var user=users.selectById(rows.getFirst());
        return user!=null && Boolean.TRUE.equals(user.getEnabled()) && !Integer.valueOf(1).equals(user.getDeleted()) ? Optional.of(user) : Optional.empty();
    }
    @Transactional
    public UserEntity login(String subject,String displayName) {
        String id=UUID.fromString(subject).toString();
        var rows=jdbc.queryForList("SELECT user_id,admitted,initialized FROM mate_center_identity WHERE center_user_id=? FOR UPDATE",id);
        if(rows.isEmpty() || !Boolean.TRUE.equals(rows.getFirst().get("admitted"))) throw denied("portal_access_pending");
        var row=rows.getFirst();
        if(row.get("user_id")!=null) {
            var user=users.selectById(((Number)row.get("user_id")).longValue());
            if(user==null || !Boolean.TRUE.equals(user.getEnabled()) || Integer.valueOf(1).equals(user.getDeleted())) throw denied("portal_account_disabled");
            if(!Boolean.TRUE.equals(row.get("initialized"))) throw denied("portal_mapping_requires_repair");
            return user;
        }
        var user=new UserEntity();
        user.setId(IdWorker.getId());user.setUsername("center_"+id.replace("-",""));
        user.setNickname(displayName==null || displayName.isBlank()?"中心用户":displayName.substring(0,Math.min(displayName.length(),64)));
        user.setPassword(null);user.setRole("user");user.setEnabled(true);user.setDeleted(0);
        users.insert(user);
        var workspace=new WorkspaceEntity();workspace.setName(user.getNickname()+" 的工作区");
        workspace.setDescription("中心身份首次接入时初始化的个人工作区");
        workspaces.create(workspace,user.getId());
        jdbc.update("UPDATE mate_center_identity SET user_id=?,initialized=true WHERE center_user_id=?",user.getId(),id);
        return user;
    }
    private static OAuth2AuthenticationException denied(String code) { return new OAuth2AuthenticationException(new OAuth2Error(code)); }
}
