package cn.campusbike.identity.application;

import cn.campusbike.identity.persistence.AdminAccountMapper;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.core.env.Environment;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

@Service
@DependsOnDatabaseInitialization
public class PresetAdminService implements UserDetailsService, InitializingBean {
  private final AdminAccountMapper accounts;
  private final PasswordEncoder passwords;
  private final Environment environment;

  public PresetAdminService(
      AdminAccountMapper accounts, PasswordEncoder passwords, Environment environment) {
    this.accounts = accounts;
    this.passwords = passwords;
    this.environment = environment;
  }

  @Override
  public void afterPropertiesSet() {
    if (accounts.findPreset() != null) {
      return;
    }
    String password = environment.getProperty("CAMPUS_ADMIN_PASSWORD");
    if (password == null || password.isBlank()) {
      throw new IllegalStateException("首次启动需要设置 CAMPUS_ADMIN_PASSWORD");
    }
    accounts.initialize(passwords.encode(password));
  }

  @Override
  public AdminPrincipal loadUserByUsername(String username) {
    var account = accounts.findPreset();
    if (account == null || !account.username().equals(username)) {
      throw new UsernameNotFoundException("账号或密码错误");
    }
    return new AdminPrincipal(
        account.id(),
        account.username(),
        account.passwordHash(),
        account.role(),
        account.enabled());
  }
}
