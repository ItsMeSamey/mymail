//! Browser sign-in. The Qt process only sees an authorization URL and the
//! mailbox address. Tokens live with this account in the Rust process.
use oauth2::{
    basic::{BasicClient, BasicErrorResponse, BasicTokenResponse},
    ureq,
    url::Url,
    AuthType, AuthUrl, AuthorizationCode, ClientId, ClientSecret, CsrfToken, EndpointNotSet,
    EndpointSet, HttpRequest, HttpResponse, PkceCodeChallenge, PkceCodeVerifier, RedirectUrl,
    RequestTokenError, Scope, TokenResponse, TokenUrl,
};
use std::{
    io::Read,
    time::{Duration, Instant},
};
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

const MICROSOFT_SCOPES: &str = "profile openid email https://outlook.office.com/IMAP.AccessAsUser.All https://outlook.office.com/SMTP.Send offline_access";
const INVALID_RESPONSE: &str = "Invalid response from the sign-in service";

fn refusal(code: &str) -> &'static str {
    match code {
        "access_denied" | "denied" => "Sign-in cancelled or access denied",
        "consent_required" | "admin_consent_required" => {
            "Your organization must approve BetterMail access"
        }
        "invalid_scope" => "The provider rejected the requested mail permissions",
        "invalid_client" | "unauthorized_client" => "The provider rejected this app registration",
        "invalid_grant" | "interaction_required" | "login_required" => {
            "Sign in again to renew mail access"
        }
        "redirect_uri_mismatch" => "The provider rejected the sign-in callback address",
        "temporarily_unavailable" | "server_error" => {
            "Sign-in service unavailable. Try again later"
        }
        _ => "The provider declined this sign-in request",
    }
}

#[derive(Debug)]
struct ExchangeError(&'static str);
impl std::fmt::Display for ExchangeError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str(self.0)
    }
}
impl std::error::Error for ExchangeError {}

fn token_error(error: RequestTokenError<ExchangeError, BasicErrorResponse>) -> &'static str {
    match error {
        RequestTokenError::Request(error) => error.0,
        RequestTokenError::ServerResponse(response) => refusal(response.error().as_ref()),
        _ => INVALID_RESPONSE,
    }
}

// Transport diagnostics expose only fixed categories, never URLs, request
// data, provider bodies, raw error strings or certificate contents.
fn transport_message(
    kind: ureq::ErrorKind,
    mut cause: Option<&(dyn std::error::Error + 'static)>,
) -> &'static str {
    use std::io::ErrorKind as Io;
    use ureq::ErrorKind as Kind;
    match kind {
        Kind::Dns => return "Could not resolve the sign-in service. Check your DNS or connection.",
        Kind::InvalidProxyUrl | Kind::ProxyConnect | Kind::ProxyUnauthorized => {
            return "Could not reach the sign-in service through the network proxy."
        }
        Kind::InvalidUrl | Kind::UnknownScheme | Kind::InsecureRequestHttpsOnly | Kind::TooManyRedirects => {
            return "Invalid sign-in service connection."
        }
        Kind::BadStatus | Kind::BadHeader => return INVALID_RESPONSE,
        _ => {}
    }
    for _ in 0..8 {
        let Some(error) = cause else { break };
        if let Some(tls) = error.downcast_ref::<rustls::Error>() {
            return if matches!(tls, rustls::Error::InvalidCertificate(_)) {
                "Could not verify the sign-in service certificate. Check your device date and network."
            } else {
                "Could not establish a secure connection to the sign-in service."
            };
        }
        if let Some(io) = error.downcast_ref::<std::io::Error>() {
            if matches!(io.kind(), Io::TimedOut | Io::WouldBlock) {
                return "The sign-in service connection timed out. Try again.";
            }
            if io.kind() == Io::PermissionDenied {
                return "Network access to the sign-in service is unavailable.";
            }
            cause = error.source().or_else(|| io.get_ref().map(|inner| inner as &(dyn std::error::Error + 'static)));
        } else {
            cause = error.source();
        }
    }
    "Could not reach the sign-in service. Check your connection"
}

// ureq returns HTTP errors separately from transport failures. Never surface
// an error_description, callback parameters or raw response bytes to the UI.
fn exchange(request: HttpRequest) -> std::result::Result<HttpResponse, ExchangeError> {
    let agent = ureq::AgentBuilder::new()
        .redirects(0)
        .https_only(!cfg!(test))
        .timeout(Duration::from_secs(25))
        .build();
    let response = match agent
        .post(&request.uri().to_string())
        .set("Content-Type", "application/x-www-form-urlencoded")
        .set("Accept", "application/json")
        .send_bytes(request.body())
    {
        Ok(response) | Err(ureq::Error::Status(_, response)) => response,
        Err(ureq::Error::Transport(error)) => {
            return Err(ExchangeError(transport_message(
                error.kind(),
                std::error::Error::source(&error),
            )))
        }
    };
    let status = response.status();
    if status == 429 || status >= 500 {
        return Err(ExchangeError(refusal("temporarily_unavailable")));
    }
    const LIMIT: u64 = 128 * 1024;
    let mut reply = oauth2::http::Response::builder().status(status);
    if let Some(mime) = response.header("Content-Type") {
        reply = reply.header("Content-Type", mime);
    }
    let mut body = Vec::new();
    response
        .into_reader()
        .take(LIMIT + 1)
        .read_to_end(&mut body)
        .map_err(|_| ExchangeError(INVALID_RESPONSE))?;
    if body.len() as u64 > LIMIT {
        return Err(ExchangeError(INVALID_RESPONSE));
    }
    if status >= 400 {
        let data: serde_json::Value = serde_json::from_slice(&body).unwrap_or_default();
        let reason = match data["error_codes"][0].as_u64() {
            Some(65001 | 90094) => "Your organization must approve mail access",
            Some(53003) => "Your organization’s access policy blocked this sign-in",
            Some(50076 | 50079) => "Sign in again and complete multifactor authentication",
            Some(50011) => "The provider rejected the sign-in callback address",
            Some(700016 | 7000218) => "The provider rejected this app registration",
            _ => refusal(data["error"].as_str().unwrap_or_default()),
        };
        return Err(ExchangeError(reason));
    }
    reply
        .body(body)
        .map_err(|_| ExchangeError(INVALID_RESPONSE))
}

impl Session {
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
            .request(&exchange)
            .map_err(token_error)?;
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
                .request(&exchange)
                .map_err(token_error)?;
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
            "google" => (
                GOOGLE,
                "https://accounts.google.com/o/oauth2/v2/auth",
                "https://oauth2.googleapis.com/token",
                "https://mail.google.com/",
            ),
            "microsoft" => (
                MICROSOFT,
                "https://login.microsoftonline.com/common/oauth2/v2.0/authorize",
                "https://login.microsoftonline.com/common/oauth2/v2.0/token",
                MICROSOFT_SCOPES,
            ),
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
            request = request
                .add_extra_param("access_type", "offline")
                .add_extra_param("prompt", "consent");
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
            .request(&exchange)
            .map_err(token_error)?;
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
    if let Some((_, code)) = params.clone().find(|(k, _)| k == "error") {
        return Some(Err(refusal(&code)));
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

#[test]
fn transport_categories_do_not_expose_raw_error_data() {
    use std::io::{Error, ErrorKind as Io};
    use ureq::ErrorKind as Kind;
    assert_eq!(
        transport_message(Kind::Dns, None),
        "Could not resolve the sign-in service. Check your DNS or connection."
    );
    let timeout = Error::new(Io::TimedOut, "synthetic private diagnostic");
    assert_eq!(
        transport_message(Kind::ConnectionFailed, Some(&timeout)),
        "The sign-in service connection timed out. Try again."
    );
    let tls = Error::new(Io::InvalidData, rustls::Error::General("synthetic private diagnostic".into()));
    assert_eq!(
        transport_message(Kind::ConnectionFailed, Some(&tls)),
        "Could not establish a secure connection to the sign-in service."
    );
    assert_eq!(
        transport_message(Kind::ProxyUnauthorized, None),
        "Could not reach the sign-in service through the network proxy."
    );
    assert_eq!(
        transport_message(Kind::InsecureRequestHttpsOnly, None),
        "Invalid sign-in service connection."
    );
}

#[test]
fn loopback_token_exchange_and_safe_errors() {
    use base64::{engine::general_purpose::URL_SAFE_NO_PAD, Engine};
    use oauth2::url::form_urlencoded;
    use sha2::{Digest, Sha256};

    fn run(status: u16, body: &'static str) -> Result<Session> {
        let (mut pending, url) = Pending::begin("microsoft", "test@example.org").unwrap();
        let mock = Server::http("127.0.0.1:0").unwrap();
        pending.client = pending
            .client
            .set_token_uri(TokenUrl::new(format!("http://{}/token", mock.server_addr())).unwrap());
        let server = std::thread::spawn(move || {
            let mut req = mock.recv_timeout(Duration::from_secs(5)).unwrap().unwrap();
            assert_eq!(req.method(), &Method::Post);
            assert_eq!(req.url(), "/token");
            let mut form = String::new();
            req.as_reader().read_to_string(&mut form).unwrap();
            let field = |key: &str| {
                form_urlencoded::parse(form.as_bytes())
                    .find(|(name, _)| name == key)
                    .unwrap()
                    .1
                    .into_owned()
            };
            let auth = Url::parse(&url).unwrap();
            let param = |key: &str| {
                auth.query_pairs()
                    .find(|(name, _)| name == key)
                    .unwrap()
                    .1
                    .into_owned()
            };
            assert_eq!(param("scope"), MICROSOFT_SCOPES);
            assert!(field("client_id") == param("client_id"));
            assert!(field("redirect_uri") == param("redirect_uri"));
            assert_eq!(field("grant_type"), "authorization_code");
            assert_eq!(field("code"), "mock+code");
            assert!(
                URL_SAFE_NO_PAD.encode(Sha256::digest(field("code_verifier")))
                    == param("code_challenge")
            );
            let response = Response::from_string(body)
                .with_status_code(status)
                .with_header(
                    "Content-Type: application/json"
                        .parse::<tiny_http::Header>()
                        .unwrap(),
                );
            req.respond(response).unwrap();
        });
        let result = pending.finish(AuthorizationCode::new("mock+code".into()));
        server.join().unwrap();
        result
    }
    let mut session = run(200, r#"{"access_token":"mock","refresh_token":"mock-refresh","expires_in":3600,"token_type":"Bearer"}"#).unwrap();
    assert!(session.access().unwrap() == "mock");
    let saved: serde_json::Value = serde_json::from_str(&session.credentials().unwrap()).unwrap();
    assert_eq!(saved["refresh"], "mock-refresh");
    assert_eq!(saved.as_object().unwrap().len(), 4);
    assert!(saved.get("access_token").is_none());
    assert_eq!(
        run(
            400,
            r#"{"error":"invalid_grant","error_codes":[53003],"error_description":"private"}"#
        )
        .err(),
        Some("Your organization’s access policy blocked this sign-in")
    );
    assert_eq!(
        run(
            401,
            r#"{"error":"invalid_client","error_description":"private"}"#
        )
        .err(),
        Some("The provider rejected this app registration")
    );
    assert_eq!(
        run(400, r#"{"error":"private"}"#).err(),
        Some("The provider declined this sign-in request")
    );
}
