//! Browser sign-in. The Qt process only sees an authorization URL and the
//! mailbox address. Tokens live with this account in the Rust process.
use oauth2::{
    basic::{BasicClient, BasicTokenResponse},
    ureq,
    url::Url,
    AuthType, AuthUrl, AuthorizationCode, ClientId, ClientSecret, CsrfToken, EndpointNotSet,
    EndpointSet, PkceCodeChallenge, PkceCodeVerifier, RedirectUrl, Scope, TokenResponse, TokenUrl,
};
use std::time::{Duration, Instant};
use tiny_http::{Method, Response, Server};

include!(concat!(env!("OUT_DIR"), "/registrations.rs"));
type Client = BasicClient<EndpointSet, EndpointNotSet, EndpointNotSet, EndpointNotSet, EndpointSet>;
type Result<T> = std::result::Result<T, &'static str>;

pub(crate) struct Session {
    pub user: String,
    pub imap: &'static str,
    pub smtp: &'static str,
    client: Client,
    token: BasicTokenResponse,
    issued: Instant,
}

fn http() -> ureq::Agent {
    ureq::AgentBuilder::new()
        .redirects(0)
        .timeout(Duration::from_secs(25))
        .build()
}

impl Session {
    #[cfg(target_os = "android")]
    pub fn credentials(&self) -> Option<String> {
        Some(serde_json::json!({"user":self.user, "host":self.imap,
            "clientId":self.client.client_id().as_str(), "refresh":self.token.refresh_token()?.secret()}).to_string())
    }

    pub fn restore(account: &serde_json::Value) -> Result<Self> {
        let user = account["user"]
            .as_str()
            .filter(|s| !s.is_empty())
            .ok_or("Missing account")?;
        let refresh = account["refresh"]
            .as_str()
            .filter(|s| !s.is_empty())
            .ok_or("Sign in again")?;
        // Never use a token endpoint supplied by persisted data.
        let (id, endpoint, imap, smtp) = match account["host"].as_str() {
            Some("imap.gmail.com" | "imap.googlemail.com") => (
                if account["clientId"].as_str() == Some(GOOGLE_MOBILE) {
                    GOOGLE_MOBILE
                } else {
                    GOOGLE
                },
                "https://oauth2.googleapis.com/token",
                "imap.gmail.com",
                "smtp.gmail.com",
            ),
            Some("outlook.office365.com" | "imap-mail.outlook.com") => (
                MICROSOFT,
                "https://login.microsoftonline.com/common/oauth2/v2.0/token",
                "outlook.office365.com",
                "smtp.office365.com",
            ),
            _ => return Err("Unsupported provider"),
        };
        if account["clientId"].as_str() != Some(id) {
            return Err("Sign in with this app registration");
        }
        let mut client = BasicClient::new(ClientId::new(id.into()))
            .set_auth_uri(AuthUrl::new(endpoint.into()).unwrap())
            .set_token_uri(TokenUrl::new(endpoint.into()).unwrap())
            .set_auth_type(AuthType::RequestBody);
        if id == GOOGLE {
            client = client.set_client_secret(ClientSecret::new(GOOGLE_PUBLIC.into()));
        }
        let refresh = oauth2::RefreshToken::new(refresh.to_owned());
        let mut token = client
            .exchange_refresh_token(&refresh)
            .request(&http())
            .map_err(|_| "Sign in again")?;
        if token.refresh_token().is_none() {
            token.set_refresh_token(Some(refresh));
        }
        Ok(Self {
            user: user.to_owned(),
            imap,
            smtp,
            client,
            token,
            issued: Instant::now(),
        })
    }

    pub fn access(&mut self) -> Result<&str> {
        if self.issued.elapsed() + Duration::from_secs(60)
            >= self.token.expires_in().unwrap_or(Duration::from_secs(3600))
        {
            let refresh = self.token.refresh_token().ok_or("Sign in again to send")?;
            let mut fresh = self
                .client
                .exchange_refresh_token(refresh)
                .request(&http())
                .map_err(|_| "Sign in again to send")?;
            if fresh.refresh_token().is_none() {
                fresh.set_refresh_token(Some(refresh.clone()));
            }
            self.token = fresh;
            self.issued = Instant::now();
        }
        Ok(self.token.access_token().secret())
    }
}

pub(crate) struct Pending {
    listener: Server,
    client: Client,
    user: String,
    google: bool,
    state: CsrfToken,
    verifier: PkceCodeVerifier,
    start: Instant,
}

impl Pending {
    pub fn begin(provider: &str, user: &str) -> Result<(Self, String)> {
        if user.is_empty() || user.chars().any(char::is_control) || !user.contains('@') {
            return Err("Enter an email address");
        }
        let (id, auth, token, scopes) = match provider {
            "google" => (GOOGLE, "https://accounts.google.com/o/oauth2/v2/auth",
                "https://oauth2.googleapis.com/token", "https://mail.google.com/"),
            "microsoft" => (MICROSOFT, "https://login.microsoftonline.com/common/oauth2/v2.0/authorize",
                "https://login.microsoftonline.com/common/oauth2/v2.0/token",
                "offline_access https://outlook.office.com/IMAP.AccessAsUser.All https://outlook.office.com/SMTP.Send"),
            _ => return Err("Unknown provider"),
        };
        let listener = Server::http("127.0.0.1:0").map_err(|_| "Cannot listen for sign-in")?;
        let port = listener.server_addr().to_ip().unwrap().port();
        let mut client = BasicClient::new(ClientId::new(id.into()))
            .set_auth_uri(AuthUrl::new(auth.into()).unwrap())
            .set_token_uri(TokenUrl::new(token.into()).unwrap())
            .set_redirect_uri(RedirectUrl::new(format!("http://localhost:{port}")).unwrap())
            .set_auth_type(AuthType::RequestBody);
        let google = provider == "google";
        if google {
            client = client.set_client_secret(ClientSecret::new(GOOGLE_PUBLIC.into()));
        }
        let (challenge, verifier) = PkceCodeChallenge::new_random_sha256();
        let mut request = client
            .authorize_url(CsrfToken::new_random)
            .set_pkce_challenge(challenge)
            .add_extra_param("login_hint", user)
            .add_scopes(scopes.split_whitespace().map(|s| Scope::new(s.into())));
        if google {
            request = request.add_extra_param("access_type", "offline");
        }
        let (url, state) = request.url();
        Ok((
            Self {
                listener,
                client,
                user: user.into(),
                google,
                state,
                verifier,
                start: Instant::now(),
            },
            url.to_string(),
        ))
    }

    pub fn poll(&self) -> Result<Option<AuthorizationCode>> {
        if self.start.elapsed() > Duration::from_secs(180) {
            return Err("Sign-in timed out");
        }
        let Some(req) = self
            .listener
            .try_recv()
            .map_err(|_| "Sign-in callback closed")?
        else {
            return Ok(None);
        };
        let host = format!(
            "localhost:{}",
            self.listener.server_addr().to_ip().unwrap().port()
        );
        let valid = req.method() == &Method::Get
            && req.url().starts_with("/?")
            && req.url().len() <= 16384
            && req
                .headers()
                .iter()
                .any(|h| h.field.equiv("Host") && h.value.as_str().eq_ignore_ascii_case(&host));
        let result = valid
            .then(|| callback(req.url(), self.state.secret()))
            .flatten();
        let message = if result.is_some() {
            "Return to BetterMail."
        } else {
            "Invalid sign-in callback."
        };
        let _ = req.respond(Response::from_string(message));
        result.transpose()
    }

    pub fn finish(self, code: AuthorizationCode) -> Result<Session> {
        let token = self
            .client
            .exchange_code(code)
            .set_pkce_verifier(self.verifier)
            .request(&http())
            .map_err(|_| "Provider refused sign-in")?;
        let (imap, smtp) = if self.google {
            ("imap.gmail.com", "smtp.gmail.com")
        } else {
            ("outlook.office365.com", "smtp.office365.com")
        };
        Ok(Session {
            user: self.user,
            imap,
            smtp,
            client: self.client,
            token,
            issued: Instant::now(),
        })
    }
}

fn callback(path: &str, expected: &str) -> Option<Result<AuthorizationCode>> {
    let url = Url::parse(&format!("http://localhost{path}")).ok()?;
    let params = url.query_pairs();
    let mut states = params.clone().filter(|(k, _)| k == "state");
    if states.next()?.1 != expected || states.next().is_some() {
        return None;
    }
    if params.clone().any(|(k, _)| k == "error") {
        return Some(Err("Sign-in cancelled"));
    }
    let mut codes = params.filter(|(k, _)| k == "code");
    let code = codes.next()?.1;
    if code.is_empty() || codes.next().is_some() {
        return None;
    }
    Some(Ok(AuthorizationCode::new(code.into_owned())))
}

#[test]
fn callback_only_accepts_the_active_request() {
    assert!(callback("/?code=a&state=b", "a").is_none());
    assert!(callback("/?state=a&code=b&code=c", "a").is_none());
    assert!(matches!(
        callback("/?state=a&error=denied", "a"),
        Some(Err(_))
    ));
    assert!(matches!(callback("/?state=a&code=b", "a"), Some(Ok(_))));
}
