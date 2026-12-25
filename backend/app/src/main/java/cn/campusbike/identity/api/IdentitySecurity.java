package cn.campusbike.identity.api;

import cn.campusbike.http.AdminPageRouteRegistry;
import cn.campusbike.http.ApiResponse;
import cn.campusbike.http.RequestIdFilter;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.crypto.password.Pbkdf2PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.logout.SecurityContextLogoutHandler;
import org.springframework.security.web.authentication.session.ChangeSessionIdAuthenticationStrategy;
import org.springframework.security.web.authentication.session.CompositeSessionAuthenticationStrategy;
import org.springframework.security.web.authentication.session.SessionAuthenticationStrategy;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CsrfAuthenticationStrategy;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.CsrfTokenRequestHandler;
import org.springframework.security.web.csrf.HttpSessionCsrfTokenRepository;
import org.springframework.security.web.csrf.XorCsrfTokenRequestAttributeHandler;

@Configuration(proxyBeanMethods = false)
public class IdentitySecurity {
  @Bean
  PasswordEncoder passwordEncoder() {
    return Pbkdf2PasswordEncoder.defaultsForSpringSecurity_v5_8();
  }

  @Bean
  AuthenticationManager authenticator(UserDetailsService users, PasswordEncoder passwords) {
    var provider = new DaoAuthenticationProvider(users);
    provider.setPasswordEncoder(passwords);
    return new ProviderManager(provider);
  }

  @Bean
  SecurityContextRepository securityContextRepository() {
    var repository = new HttpSessionSecurityContextRepository();
    repository.setDisableUrlRewriting(true);
    return repository;
  }

  @Bean
  HttpSessionCsrfTokenRepository csrfTokens() {
    return new HttpSessionCsrfTokenRepository();
  }

  @Bean
  SessionAuthenticationStrategy identitySessionStrategy(HttpSessionCsrfTokenRepository tokens) {
    return new CompositeSessionAuthenticationStrategy(
        List.of(
            new ChangeSessionIdAuthenticationStrategy(), new CsrfAuthenticationStrategy(tokens)));
  }

  @Bean
  SecurityContextLogoutHandler logoutHandler(SecurityContextRepository contexts) {
    var handler = new SecurityContextLogoutHandler();
    handler.setSecurityContextRepository(contexts);
    return handler;
  }

  /** 公开 GET 白名单：固定静态资源与接口路径 + 注册表自动发现的管理页路径。 */
  public static List<String> permittedGetPaths(AdminPageRouteRegistry pages) {
    Set<String> paths = new LinkedHashSet<>();
    paths.add("/api/v1/health");
    paths.add("/api/v1/auth/csrf");
    paths.add("/");
    paths.add("/index.html");
    paths.add("/assets/**");
    paths.addAll(pages.paths());
    return List.copyOf(paths);
  }

  @Bean
  SecurityFilterChain apiSecurity(
      HttpSecurity http,
      SecurityContextRepository contexts,
      HttpSessionCsrfTokenRepository tokens,
      ObjectMapper json,
      AdminPageRouteRegistry pages)
      throws Exception {
    return http.securityContext(context -> context.securityContextRepository(contexts))
        .requestCache(AbstractHttpConfigurer::disable)
        .logout(AbstractHttpConfigurer::disable)
        .csrf(csrf -> csrf.csrfTokenRepository(tokens).csrfTokenRequestHandler(headerOnlyCsrf()))
        .exceptionHandling(
            errors ->
                errors
                    .authenticationEntryPoint(
                        (request, response, exception) ->
                            writeError(request, response, json, 401, 1002, "请先登录"))
                    .accessDeniedHandler(
                        (request, response, exception) ->
                            writeError(request, response, json, 403, 1003, "权限不足或写入凭据无效")))
        .authorizeHttpRequests(
            access ->
                access
                    .dispatcherTypeMatchers(DispatcherType.ERROR)
                    .permitAll()
                    .requestMatchers(
                        HttpMethod.GET, permittedGetPaths(pages).toArray(String[]::new))
                    .permitAll()
                    .requestMatchers(HttpMethod.POST, "/api/v1/auth/login")
                    .permitAll()
                    .requestMatchers("/api/v1/**")
                    .hasRole("ADMIN")
                    .anyRequest()
                    .denyAll())
        .build();
  }

  private CsrfTokenRequestHandler headerOnlyCsrf() {
    var maskedTokens = new XorCsrfTokenRequestAttributeHandler();
    return new CsrfTokenRequestHandler() {
      @Override
      public void handle(
          HttpServletRequest request,
          HttpServletResponse response,
          Supplier<CsrfToken> deferredToken) {
        maskedTokens.handle(request, response, deferredToken);
      }

      @Override
      public String resolveCsrfTokenValue(HttpServletRequest request, CsrfToken token) {
        return request.getHeader(token.getHeaderName()) == null
            ? null
            : maskedTokens.resolveCsrfTokenValue(request, token);
      }
    };
  }

  private void writeError(
      HttpServletRequest request,
      HttpServletResponse response,
      ObjectMapper json,
      int status,
      int code,
      String message)
      throws IOException {
    response.setStatus(status);
    response.setContentType(MediaType.APPLICATION_JSON_VALUE);
    json.writeValue(
        response.getOutputStream(),
        new ApiResponse<>(
            code, message, (String) request.getAttribute(RequestIdFilter.REQUEST_ID), null));
  }
}
