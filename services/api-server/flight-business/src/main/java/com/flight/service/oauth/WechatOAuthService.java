package com.flight.service.oauth;

import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

import java.util.UUID;

/**
 * Simulated WeChat OAuth 2.0 service.
 * <p>
 * This is a <b>demonstration / mock</b> implementation. It simulates the WeChat OAuth 2.0
 * authorization-code flow (code &rarr; access_token &rarr; openid) without requiring a real
 * WeChat Open Platform developer account.
 * </p>
 *
 * <h3>Production replacement checklist</h3>
 * <ol>
 *   <li>Replace {@link #getAuthorizationUrl()} with a real WeChat OAuth URL:
 *       {@code https://open.weixin.qq.com/connect/qrconnect?appid=APPID&redirect_uri=REDIRECT_URI&response_type=code&scope=snsapi_login&state=STATE}
 *   </li>
 *   <li>Replace {@link #getOpenId(String)} with real HTTP calls to:
 *       <ol>
 *         <li>{@code https://api.weixin.qq.com/sns/oauth2/access_token} — exchange code for access_token + openid</li>
 *         <li>{@code https://api.weixin.qq.com/sns/userinfo} — (optional) fetch user profile with access_token</li>
 *       </ol>
 *   </li>
 *   <li>Add configuration properties: {@code wechat.oauth.app-id}, {@code wechat.oauth.app-secret},
 *       {@code wechat.oauth.redirect-uri}</li>
 * </ol>
 *
 * <h3>WeChat OAuth 2.0 official docs</h3>
 * <a href="https://developers.weixin.qq.com/doc/oplatform/Website_App/WeChat_Login/Wechat_Login.html">
 *   WeChat Official Account — Website App Login Guide
 * </a>
 */
@Service
@Profile("dev")
@Slf4j
public class WechatOAuthService {

    /**
     * Generates a simulated WeChat OAuth authorization URL.
     * <p>
     * In production, this would return the real WeChat QR-connect URL pointing to
     * {@code https://open.weixin.qq.com/connect/qrconnect} with your appid, redirect_uri,
     * and a random state for CSRF protection.
     * </p>
     *
     * @return the mock authorization URL served by this application
     */
    public String getAuthorizationUrl() {
        // Production: return "https://open.weixin.qq.com/connect/qrconnect"
        //     + "?appid=" + appId
        //     + "&redirect_uri=" + URLEncoder.encode(redirectUri, StandardCharsets.UTF_8)
        //     + "&response_type=code"
        //     + "&scope=snsapi_login"
        //     + "&state=" + generateState();
        log.debug("WeChat OAuth: returning simulated authorization URL");
        return "http://localhost:8082/api/auth/oauth/wechat/mock-authorize";
    }

    /**
     * Simulates the WeChat code &rarr; access_token &rarr; openid exchange.
     * <p>
     * In production, this method would:
     * <ol>
     *   <li>HTTP POST to {@code /sns/oauth2/access_token} with appid, secret, code, grant_type</li>
     *   <li>Parse the JSON response to extract {@code access_token} and {@code openid}</li>
     *   <li>Optionally call {@code /sns/userinfo} to get nickname, avatar, etc.</li>
     * </ol>
     * </p>
     * <p>
     * The simulated implementation returns the code itself as the openid, prefixed for
     * traceability.
     * </p>
     *
     * @param code the authorization code (real WeChat) or a mock code (simulated)
     * @return the user's WeChat openid
     */
    public String getOpenId(String code) {
        if (code == null || code.isBlank()) {
            throw new IllegalArgumentException("WeChat OAuth code must not be empty");
        }

        // Production: HTTP POST to WeChat /sns/oauth2/access_token
        //   params: { appid, secret, code, grant_type: "authorization_code" }
        //   response JSON: { access_token, expires_in, refresh_token, openid, scope, unionid }
        //   Then optionally call /sns/userinfo for nickname/avatar.

        String simulatedOpenId = "wechat_" + code;
        log.info("WeChat OAuth: simulated openid={} for code={}", simulatedOpenId, code);
        return simulatedOpenId;
    }

    /**
     * Generates a random state token for CSRF protection.
     * Used in the real WeChat flow to prevent cross-site request forgery.
     *
     * @return a random UUID string
     */
    public String generateState() {
        return UUID.randomUUID().toString().replace("-", "");
    }
}
