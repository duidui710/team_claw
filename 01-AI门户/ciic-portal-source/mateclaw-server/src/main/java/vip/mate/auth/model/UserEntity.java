package vip.mate.auth.model;

import com.baomidou.mybatisplus.annotation.*;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 用户实体
 *
 * @author MateClaw Team
 */
@Data
@TableName("mate_user")
public class UserEntity {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    /** 用户名 */
    private String username;

    /**
     * 密码（BCrypt加密）。WRITE_ONLY: accepted from request bodies (login / user
     * creation) but never serialized into a response, so the bcrypt hash cannot
     * leak via endpoints that return UserEntity (e.g. GET /auth/users).
     */
    @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
    private String password;

    /** 昵称 */
    private String nickname;

    /** 手工录入部门名称，不作为主数据身份标识或授权依据。 */
    private String department;

    /** 手工录入职位名称，不代表平台角色。 */
    private String jobTitle;

    /** 头像URL */
    private String avatar;

    /** 邮箱 */
    private String email;

    /** 角色：admin / user */
    private String role;

    /** MDM 组织编码（主数据同步的用户关联到所属组织）。 */
    private String orgCode;

    /** MDM 人员 CODE，用于稳定定位门户账号。 */
    private String mdmPersonCode;

    /** 是否仍需提醒用户修改初始密码。 */
    private Boolean mustChangePassword;

    /** 是否启用 */
    private Boolean enabled;

    /** Server-only credential generation. Password changes invalidate older JWTs. */
    @JsonIgnore
    private Long tokenVersion;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;

    private Integer deleted;
}
