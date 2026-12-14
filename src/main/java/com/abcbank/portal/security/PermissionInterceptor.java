package com.abcbank.portal.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import java.util.Locale;

/** Central API authorization for modules not guarded directly by a controller. */
@Component
public class PermissionInterceptor implements HandlerInterceptor {
  private final PermissionService permissions;
  public PermissionInterceptor(PermissionService permissions) { this.permissions=permissions; }
  @Override public boolean preHandle(HttpServletRequest request,HttpServletResponse response,Object handler) {
    String method=request.getMethod().toUpperCase(Locale.ROOT), path=com.abcbank.portal.config.PortalPaths.relative(request);
    if(!(handler instanceof org.springframework.web.method.HandlerMethod h)
        || !h.getBeanType().getPackageName().startsWith("com.abcbank.portal")) return true;
    // A mobile customer token must never reach a control panel handler.
    Authentication current=SecurityContextHolder.getContext().getAuthentication();
    if(current!=null && current.getAuthorities().stream().anyMatch(a->"ROLE_CUSTOMER".equals(a.getAuthority())))
      throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.FORBIDDEN,"Control panel access denied");
    if("OPTIONS".equals(method)) return true;

    // Header notifications are the signed-in user's branch-scoped inbox, not
    // Push Notification campaign management. The controller enforces branch
    // scope for both reading the header and marking inbox items as read.
    if (("GET".equals(method) && path.equals("/mobile-utilities/notifications/header"))
        || ("POST".equals(method) && path.equals("/mobile-utilities/notifications/mark-read"))) return true;

    if(path.equals("/settings/my-access") || path.startsWith("/settings/roles") || path.startsWith("/settings/access-users")) return true;
    if(path.startsWith("/auth/login") || path.startsWith("/auth/verify-otp") || path.startsWith("/auth/refresh") || path.startsWith("/auth/logout")) return true;
    String module=null, action=null;
    if(path.startsWith("/mobile-utilities/images")) module="Image Uploading";
    else if(path.startsWith("/mobile-utilities/notifications")) module="Push Notification";
    else if(path.startsWith("/mobile-utilities/device-resets")) module="Device Reset";
    else if(path.startsWith("/mobile-utilities/inbox-notifications")) module="Notification";
    else if(path.startsWith("/settings/themes") || (path.startsWith("/themes") && !"GET".equals(method))) module="Change Colour Theme";
    else if(path.startsWith("/banners")) module="Banners & Content";
    else if(path.equals("/branches") || path.startsWith("/branches/")) module="Branch Master";
    else if(path.equals("/banks") || (path.startsWith("/banks/") && !path.endsWith("/theme"))) module="Bank Master";
    else if(path.equals("/user-management") || path.startsWith("/user-management/")) {
      module=path.endsWith("/assign-password")?"Assign Password":"User Master";
    } else if(path.startsWith("/dashboard/")) module="Dashboard";
    else if(path.equals("/auth/profile") || path.equals("/auth/profile/")) module="Profile";
    else if(path.startsWith("/auth/change-password")) module="Change Password";
    if(module==null) return true;
    if("GET".equals(method) || path.endsWith("/header") || path.endsWith("/mark-read") || path.endsWith("/read-all") || path.endsWith("/read") || path.endsWith("/lookup")) action="view";
    else if(path.endsWith("/authorize") || ("POST".equals(method) && path.endsWith("/send"))) action="verify";
    else if(path.endsWith("/assign-password") || path.endsWith("/status") || path.startsWith("/auth/change-password")) action="edit";
    else if("POST".equals(method) || "PATCH".equals(method)) action="create";
    else if("PUT".equals(method)) action="edit";
    else if("DELETE".equals(method)) action="delete";
    if(action==null) return true;
    Authentication auth=SecurityContextHolder.getContext().getAuthentication();
    permissions.require(auth,module,action);
    return true;
  }
}
