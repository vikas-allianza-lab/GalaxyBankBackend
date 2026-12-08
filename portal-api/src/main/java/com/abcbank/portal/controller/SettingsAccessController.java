package com.abcbank.portal.controller;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.security.core.Authentication;
import com.abcbank.portal.security.PermissionService;

import java.util.*;

@RestController
@RequestMapping("/settings")
public class SettingsAccessController {
    private final JdbcTemplate db;
    private final ObjectMapper mapper;
    private final PermissionService permissionService;
    public SettingsAccessController(JdbcTemplate db, ObjectMapper mapper, PermissionService permissionService) { this.db=db; this.mapper=mapper; this.permissionService=permissionService; }

    @GetMapping("/roles")
    public List<Map<String,Object>> list(Authentication auth) {
        requireRolePageAccess(auth, "view");
        List<Map<String,Object>> rows=db.queryForList("select r.id,r.role_name,r.description,r.active,r.system_role,coalesce((select count(*) from public.\"MB001001\" u where u.user_type in ('STAFF','ADMIN') and (lower(coalesce(u.user_role,'') || ' - ' || coalesce(u.sys_role,''))=lower(r.role_name) or lower(coalesce(u.sys_role,''))=lower(r.role_name) or lower(coalesce(u.user_role,''))=lower(r.role_name))),0) assigned_users,coalesce(r.permissions,'[]'::jsonb)::text permissions from public.\"MB008005\" r order by r.system_role desc,r.role_name");
        return rows.stream().map(this::role).toList();
    }

    @PostMapping("/roles") @Transactional
    public Map<String,Object> create(@RequestBody Map<String,Object> body, Authentication auth) {
        requireRolePageAccess(auth, "create"); validate(body);
        String id=Objects.toString(body.getOrDefault("id","role-"+UUID.randomUUID()));
        try {
            db.update("insert into public.\"MB008005\"(id,role_name,description,active,system_role,permissions,created_by,updated_by) values (?,?,?,?,?,?::jsonb,?,?)",
                    id, name(body), Objects.toString(body.get("description"),""), active(body), Boolean.TRUE.equals(body.get("systemRole")), json(body.get("permissions")), uid(auth), uid(auth));
        } catch (org.springframework.dao.DuplicateKeyException e) { throw new ResponseStatusException(HttpStatus.CONFLICT,"A role with this name already exists."); }
        return find(id);
    }

    @PutMapping("/roles/{id}") @Transactional
    public Map<String,Object> update(@PathVariable String id,@RequestBody Map<String,Object> body,Authentication auth) {
        requireRolePageAccess(auth, "edit"); validate(body);
        int n=db.update("update public.\"MB008005\" set role_name=?,description=?,active=?,permissions=?::jsonb,updated_by=?,updated_at=now() where id=?",
                name(body),Objects.toString(body.get("description"),""),active(body),json(body.get("permissions")),uid(auth),id);
        if(n==0) throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Role not found.");
        return find(id);
    }

    @DeleteMapping("/roles/{id}") @Transactional
    public Map<String,String> delete(@PathVariable String id,Authentication auth) {
        requireRolePageAccess(auth, "delete");
        Integer count=db.queryForObject("select count(*) from public.\"MB001001\" where lower(coalesce(sys_role,''))=lower((select role_name from public.\"MB008005\" where id=?)) or lower(coalesce(user_role,''))=lower((select role_name from public.\"MB008005\" where id=?))",Integer.class,id,id);
        if(count!=null&&count>0) throw new ResponseStatusException(HttpStatus.CONFLICT,"This role is assigned to users and cannot be deleted.");
        int n=db.update("delete from public.\"MB008005\" where id=? and system_role=false",id);
        if(n==0) throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Role not found or system role cannot be deleted.");
        return Map.of("message","Role deleted successfully.");
    }

    @GetMapping("/my-access")
    public Map<String,Object> myAccess(Authentication auth) {
        if(auth==null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,"Authentication required.");
        return permissionService.access(Long.parseLong(auth.getName()));
    }

    /** Staff list for individual access overrides. Super Admin only. */
    @GetMapping("/access-users")
    public List<Map<String,Object>> accessUsers(Authentication auth) {
        requireSuperAdmin(auth);
        return db.queryForList("select user_id,full_name,user_name,user_role,sys_role,branch,status from public.\"MB001001\" where user_type='STAFF' order by full_name,user_id");
    }

    @GetMapping("/access-users/{userId}")
    public Map<String,Object> userAccess(@PathVariable long userId, Authentication auth) {
        requireSuperAdmin(auth);
        Map<String,Object> user=db.queryForMap("select user_id,full_name,user_name,user_role,sys_role,branch,status from public.\"MB001001\" where user_id=? and user_type='STAFF'",userId);
        Map<String,Object> effective=permissionService.access(userId);
        List<Map<String,Object>> overrides=db.queryForList("select module,actions::text actions from public.\"MB008009\" where user_id=? and active=true order by module",userId);
        overrides.forEach(o -> o.put("actions", parseActionList(Objects.toString(o.get("actions"),"[]"))));
        user.put("roleName",effective.get("roleName")); user.put("permissions",effective.get("permissions")); user.put("overrides",overrides);
        return user;
    }

    /** Replace a user's complete override set atomically. Empty actions explicitly revoke that module. */
    @PutMapping("/access-users/{userId}") @Transactional
    public Map<String,Object> updateUserAccess(@PathVariable long userId,@RequestBody Map<String,Object> body,Authentication auth) {
        requireSuperAdmin(auth);
        Integer exists=db.queryForObject("select count(*) from public.\"MB001001\" where user_id=? and user_type='STAFF'",Integer.class,userId);
        if(exists==null||exists==0) throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Staff user not found.");
        if(!(body.get("permissions") instanceof List<?> permissions)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Permissions list is required.");
        Set<String> allowed=Set.of("view","create","edit","delete","approve","verify");
        Set<String> seen=new HashSet<>();
        for(Object item:permissions) {
            if(!(item instanceof Map<?,?> p) || !(p.get("module") instanceof String module) || module.isBlank() || !(p.get("actions") instanceof List<?> actions)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Each permission requires module and actions.");
            if(!seen.add(module)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Duplicate module: "+module);
            for(Object a:actions) if(!(a instanceof String action)||!allowed.contains(action)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Unsupported permission action.");
        }
        db.update("delete from public.\"MB008009\" where user_id=?",userId);
        for(Object item:permissions) { Map<?,?> p=(Map<?,?>)item; db.update("insert into public.\"MB008009\"(user_id,module,actions,active,modified_by,modified_at) values (?, ?, ?::jsonb, true, ?, now())",userId,Objects.toString(p.get("module")),json(p.get("actions")),uid(auth)); }
        return userAccess(userId,auth);
    }

    private Map<String,Object> find(String id) { return role(db.queryForMap("select r.id,r.role_name,r.description,r.active,r.system_role,coalesce((select count(*) from public.\"MB001001\" u where u.user_type in ('STAFF','ADMIN') and (lower(coalesce(u.user_role,'') || ' - ' || coalesce(u.sys_role,''))=lower(r.role_name) or lower(coalesce(u.sys_role,''))=lower(r.role_name) or lower(coalesce(u.user_role,''))=lower(r.role_name))),0) assigned_users,coalesce(r.permissions,'[]'::jsonb)::text permissions from public.\"MB008005\" r where r.id=?",id)); }
    private Map<String,Object> role(Map<String,Object> r) {
        Map<String,Object> out=new LinkedHashMap<>(); out.put("id",r.get("id")); out.put("name",r.get("role_name")); out.put("description",r.get("description"));
        out.put("status",Boolean.TRUE.equals(r.get("active"))?"Active":"Inactive"); out.put("assignedUsers",((Number)r.get("assigned_users")).intValue()); out.put("systemRole",Boolean.TRUE.equals(r.get("system_role"))); out.put("permissions",parsePermissions(Objects.toString(r.get("permissions"),"[]"))); return out;
    }
    private List<String> parseActionList(String s) { try { return mapper.readValue(s,new TypeReference<List<String>>(){}); } catch(Exception e) { return List.of(); } }
    private List<Map<String,Object>> parsePermissions(String s) { try { return mapper.readValue(s,new TypeReference<List<Map<String,Object>>>(){}); } catch(Exception e){return List.of();} }
    private String json(Object value) { try { return mapper.writeValueAsString(value==null?List.of():value); } catch(Exception e){ throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid role permissions."); } }
    private void validate(Map<String,Object> b) {
        String n=name(b),d=Objects.toString(b.get("description"),"").trim();
        if(n.length()<2||n.length()>60) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Role name must contain 2 to 60 characters.");
        if(d.length()<10||d.length()>250) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Description must contain 10 to 250 characters.");
        if(!(b.get("permissions") instanceof List<?> permissions)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Select at least one screen permission.");
        Set<String> allowed=Set.of("view","create","edit","verify","delete","approve");
        for(Object item:permissions){
            if(!(item instanceof Map<?,?> permission) || !(permission.get("module") instanceof String module) || module.isBlank() || !(permission.get("actions") instanceof List<?> actions))
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Each permission must contain a screen and action list.");
            for(Object action:actions) if(!(action instanceof String a) || !allowed.contains(a))
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Unsupported permission action.");
        }
    }
    private String name(Map<String,Object> b){return Objects.toString(b.get("name"),"").trim();}
    private boolean active(Map<String,Object> b){return "Active".equalsIgnoreCase(Objects.toString(b.get("status"),"Active"));}
    private long uid(Authentication a){return Long.parseLong(a.getName());}
    private void requireSuperAdmin(Authentication a) { if(!permissionService.isSuperAdmin(a)) throw new ResponseStatusException(a==null?HttpStatus.UNAUTHORIZED:HttpStatus.FORBIDDEN,"Super Admin access required."); }
    private void requireRolePageAccess(Authentication a,String action) { permissionService.require(a,"Roles and Access Control",action); }
}
