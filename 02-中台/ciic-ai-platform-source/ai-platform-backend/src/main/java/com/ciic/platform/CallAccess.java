package com.ciic.platform;

/** Call reads never grant application-secret or upstream-credential access. Rechecked per read. */
final class CallAccess {
    private static final String MEMBER="(a.owner_id=u.id OR EXISTS (SELECT 1 FROM application_member m WHERE m.app_id=a.id AND m.user_id=u.id))";
    private static final String USING="((c.source='TRIAL' AND c.user_id=u.id) OR (c.source='FORMAL' AND "+MEMBER+"))";
    private static final String PROVIDING="EXISTS (SELECT 1 FROM capability provider_cap WHERE provider_cap.id=c.capability_id AND provider_cap.owner_id=u.id)";
    static final String VISIBLE=scope("u.role='PLATFORM_ADMIN' OR "+USING+" OR "+PROVIDING);
    private static String scope(String predicate){return "EXISTS (SELECT 1 FROM platform_user u WHERE u.id=? AND u.status='ACTIVE' AND ("+predicate+"))";}
    static String forView(String view){return switch(view==null?"accessible":view){case "accessible"->VISIBLE;case "used"->scope(USING);case "provided"->scope(PROVIDING);case "all"->scope("u.role='PLATFORM_ADMIN'");default->throw new ApiException(422,"INVALID_QUERY","调用查看范围无效");};}
    private CallAccess() {}
}
