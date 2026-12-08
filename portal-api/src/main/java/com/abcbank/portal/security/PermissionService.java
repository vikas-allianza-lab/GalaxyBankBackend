package com.abcbank.portal.security;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.security.core.Authentication;
import java.util.*;

/** Database-backed permissions. No role or user permission decisions are cached. */
@Service
public class PermissionService {
  private final JdbcTemplate db; private final ObjectMapper mapper;
  public PermissionService(JdbcTemplate db, ObjectMapper mapper) { this.db=db; this.mapper=mapper; }

  public Map<String,Object> access(long userId) {
    Map<String,Object> u = db.queryForMap("select user_id,user_type,user_role,sys_role,branch,status from public.\"MB001001\" where user_id=?", userId);
    if (!"ACTIVE".equalsIgnoreCase(Objects.toString(u.get("status"),""))) throw new ResponseStatusException(HttpStatus.FORBIDDEN,"User account is not active.");
    boolean superAdmin = isSuperAdminRow(u);
    String userRole=Objects.toString(u.get("user_role"),"").trim();
    String sysRole=Objects.toString(u.get("sys_role"),"").trim();
    String roleName = userRole + " - " + sysRole;
    if (superAdmin) return Map.of("userId",userId,"roleName","Super Admin","permissions",List.of(),"configured",true,"superAdmin",true,"branch",Objects.toString(u.get("branch"),""));
    List<Map<String,Object>> rows=db.queryForList("select active,coalesce(permissions,'[]'::jsonb)::text permissions from public.\"MB008005\" where lower(role_name)=lower(?)",roleName);
    List<Map<String,Object>> base=rows.isEmpty()||!Boolean.TRUE.equals(rows.get(0).get("active"))?new ArrayList<>():parse(Objects.toString(rows.get(0).get("permissions"),"[]"));
    Map<String,Set<String>> merged=new LinkedHashMap<>();
    for(Map<String,Object> p:base) { String m=Objects.toString(p.get("module"),""); if(!m.isBlank()) merged.put(m,new LinkedHashSet<>(strings(p.get("actions")))); }
    List<Map<String,Object>> overrides=db.queryForList("select module,actions::text actions from public.\"MB008009\" where user_id=? and active=true",userId);
    for(Map<String,Object> p:overrides) { String m=Objects.toString(p.get("module"),""); if(!m.isBlank()) merged.put(m,new LinkedHashSet<>(parseStrings(Objects.toString(p.get("actions"),"[]")))); }
    List<Map<String,Object>> result=new ArrayList<>(); merged.forEach((m,a)->{if(!a.isEmpty()) result.add(Map.of("module",m,"actions",new ArrayList<>(a)));});
    return Map.of("userId",userId,"roleName",roleName,"permissions",result,"configured",!result.isEmpty(),"superAdmin",false,"branch",Objects.toString(u.get("branch"),""));
  }
  public boolean isSuperAdmin(Authentication auth) { if(auth==null) return false; try { return isSuperAdminRow(db.queryForMap("select user_type,user_role,sys_role from public.\"MB001001\" where user_id=?",Long.parseLong(auth.getName()))); } catch(Exception e){return false;} }
  private boolean isSuperAdminRow(Map<String,Object> u) { return "ADMIN".equalsIgnoreCase(Objects.toString(u.get("user_type"),"")) && Objects.toString(u.get("user_role"),"").toLowerCase(Locale.ROOT).contains("super admin"); }
  public void require(Authentication auth,String module,String action) {
    if(auth==null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,"Authentication required.");
    Map<String,Object> a=access(Long.parseLong(auth.getName())); if(Boolean.TRUE.equals(a.get("superAdmin"))) return;
    boolean ok=((List<Map<String,Object>>)a.get("permissions")).stream().anyMatch(p->module.equals(p.get("module"))&&strings(p.get("actions")).contains(action));
    if(!ok) throw new ResponseStatusException(HttpStatus.FORBIDDEN,"You do not have "+action+" permission for "+module+".");
  }
  public List<Map<String,Object>> parse(String s) { try{return mapper.readValue(s,new TypeReference<List<Map<String,Object>>>(){});}catch(Exception e){return List.of();} }
  public List<String> strings(Object x) { if(x instanceof Collection<?> c) return c.stream().map(String::valueOf).toList(); return List.of(); }
  private List<String> parseStrings(String s){try{return mapper.readValue(s,new TypeReference<List<String>>(){});}catch(Exception e){return List.of();}}
}
