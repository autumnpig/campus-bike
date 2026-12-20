package cn.campusbike.identity.application;

import cn.campusbike.identity.persistence.IdentityAuditMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.stereotype.Service;

@Service
public class IdentityService {
  private static final Logger LOG = LoggerFactory.getLogger(IdentityService.class);

  private final AuthenticationManager authentication;
  private final IdentityAuditMapper audit;
  private final LoginRateLimit loginRate;

  public IdentityService(
      AuthenticationManager authentication, IdentityAuditMapper audit, LoginRateLimit loginRate) {
    this.authentication = authentication;
    this.audit = audit;
    this.loginRate = loginRate;
  }

  public Authentication login(String username, String password, String source, String requestId) {
    Authentication authenticated;
    try {
      loginRate.recordAttempt(source);
      authenticated =
          authentication.authenticate(
              UsernamePasswordAuthenticationToken.unauthenticated(username, password));
    } catch (LoginRateLimitException failure) {
      audit.append(null, requestId, "AUTH_LOGIN", "REJECTED", 1005);
      throw failure;
    } catch (AuthenticationException failure) {
      if (failure instanceof AuthenticationServiceException) {
        throw failure;
      }
      audit.append(null, requestId, "AUTH_LOGIN", "REJECTED", 1002);
      throw failure;
    }
    var admin = (AdminPrincipal) authenticated.getPrincipal();
    audit.append(admin.id(), requestId, "AUTH_LOGIN", "SUCCEEDED", 0);
    return authenticated;
  }

  public void logout(AdminPrincipal admin, String requestId) {
    try {
      audit.append(admin.id(), requestId, "AUTH_LOGOUT", "SUCCEEDED", 0);
    } catch (DataAccessException failure) {
      LOG.error(
          "会话已撤销，退出审计写入失败，adminId={}，requestId={}，原因={}",
          admin.id(),
          requestId,
          failure.getClass().getSimpleName());
      throw failure;
    }
  }
}
