package com.ciic.platform;

import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Stable subject mapping after a trusted group adapter verifies a login result; no public login shortcut. */
@Service
public final class ExternalIdentities {
 public record VerifiedSubject(String provider,String subject){}
 record LocalAccount(String id,String role){}
 public interface LoginVerifier { VerifiedSubject verify(String loginResult); }
 final JdbcTemplate db;final TransactionTemplate tx;
 ExternalIdentities(JdbcTemplate db,PlatformTransactionManager manager){this.db=db;tx=new TransactionTemplate(manager);}
 void validate(String provider,String subject){if(!OrganizationDirectory.identifier(provider,64)||subject==null||subject.isBlank()||subject.length()>255||subject.chars().anyMatch(c->c<' '||c==127))throw new ApiException(422,"INVALID_IDENTITY","外部身份映射无效");}
 public void bindTrusted(String provider,String subject,String user){bindTrusted(provider,subject,user,false);}
 void bindInitialTrusted(String provider,String subject,String user){bindTrusted(provider,subject,user,true);}
 private void bindTrusted(String provider,String subject,String user,boolean initial){validate(provider,subject);try{tx.executeWithoutResult(s->{
  var users=db.queryForList("SELECT id FROM platform_user WHERE id=? FOR UPDATE",user);if(users.isEmpty())throw new ApiException(422,"UNKNOWN_USER","内部用户不存在");
  if (initial && Boolean.TRUE.equals(db.queryForObject("""
      SELECT EXISTS(SELECT 1 FROM external_identity_mapping WHERE provider=? AND user_id=? AND subject<>?)
      """, Boolean.class, provider, user, subject))) throw new ApiException(409, "IDENTITY_CONFLICT", "管理员已绑定其他用户中心身份");
  var previous=db.queryForList("SELECT user_id FROM external_identity_mapping WHERE provider=? AND subject=?",provider,subject);
  if(!previous.isEmpty()){if(!user.equals(previous.getFirst().get("user_id")))throw new ApiException(409,"IDENTITY_CONFLICT","外部身份已映射其他用户");return;}
  db.update("INSERT INTO external_identity_mapping(provider,subject,user_id) VALUES(?,?,?)",provider,subject,user);
 });}catch(DuplicateKeyException e){throw new ApiException(409,"IDENTITY_CONFLICT","外部身份映射并发冲突");}}
 public String resolveVerified(VerifiedSubject subject){return resolveAccount(subject).id();}

 LocalAccount resolveAccount(VerifiedSubject subject) {
  if (subject == null) throw new ApiException(401, "INVALID_IDENTITY", "缺少已验证身份");
  validate(subject.provider(), subject.subject());
  var users = db.query("""
      SELECT u.id, u.role
      FROM external_identity_mapping m JOIN platform_user u ON u.id = m.user_id
      WHERE m.provider = ? AND m.subject = ? AND u.status = 'ACTIVE'
      """, (row, index) -> new LocalAccount(row.getString("id"), row.getString("role")),
      subject.provider(), subject.subject());
  if (users.isEmpty()) throw new ApiException(403, "IDENTITY_UNMAPPED", "身份未映射或已停用");
  return users.getFirst();
 }
}
