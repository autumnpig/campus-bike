package cn.campusbike.identity.application;

import java.util.List;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.User;

public final class AdminPrincipal extends User {
  private final long id;
  private final String role;

  public AdminPrincipal(
      long id, String username, String passwordHash, String role, boolean enabled) {
    super(
        username,
        passwordHash,
        enabled,
        true,
        true,
        true,
        List.of(new SimpleGrantedAuthority("ROLE_" + role)));
    this.id = id;
    this.role = role;
  }

  public long id() {
    return id;
  }

  public String role() {
    return role;
  }
}
