// Package protocol holds the fixed values and types of the platform protocol (see protocol/ at the
// repository root). They are maintained by hand.
package protocol

// Version is the protocol version the connector speaks.
const Version = "0.0.4"

// Product is the product name.
const Product = "duofolk"

// EnvPrefix starts the names of the environment variables the connector sets for runtimes.
const EnvPrefix = "DUOFOLK_"

// AgentTokenPrefix starts every Agent token.
const AgentTokenPrefix = "dfa_"

// OnboardingPrefix starts every onboarding code.
const OnboardingPrefix = "dfc_"

// TicketPrefix starts every WebSocket ticket.
const TicketPrefix = "dft_"

// ErrorCodes maps protocol error names to their numeric codes.
var ErrorCodes = map[string]int{
	"AUTH_REQUIRED":                  10001,
	"AUTH_SERVICE_UNAVAILABLE":       10002,
	"CREDENTIAL_INVALID":             10003,
	"CREDENTIAL_NOT_ALLOWED":         10004,
	"NOT_FOUND":                      10005,
	"RATE_LIMITED":                   10006,
	"INTERNAL":                       10007,
	"UNAVAILABLE":                    10008,
	"FORBIDDEN":                      10009,
	"INVALID_ARGUMENT":               10010,
	"INVALID_MESSAGE":                10011,
	"UNSUPPORTED_TYPE":               10012,
	"UPGRADE_REQUIRED":               10013,
	"REQUEST_EXPIRED":                10014,
	"IDEMPOTENCY_CONFLICT":           10015,
	"ACCOUNT_BANNED":                 20001,
	"USER_DEACTIVATED":               20002,
	"EMAIL_ALREADY_REGISTERED":       20003,
	"REGISTRATION_CLOSED":            20004,
	"EMAIL_CODE_INCORRECT":           20005,
	"INVITE_CODE_INVALID":            20006,
	"INVITE_CODE_ALREADY_USED":       20007,
	"ONBOARDING_CODE_USED":           20008,
	"ONBOARDING_CODE_EXPIRED":        20009,
	"FRIEND_LIMIT_REACHED":           20010,
	"FRIEND_REQUEST_PENDING":         20011,
	"ALREADY_FRIENDS":                20012,
	"NOT_FRIENDS":                    20013,
	"CANNOT_REMOVE_OWNER":            20014,
	"NOT_AGENT_OWNER":                20015,
	"UNSUPPORTED_RUNTIME":            20016,
	"FRIEND_REQUEST_COOLDOWN":        20017,
	"NOT_MEMBER":                     30001,
	"MESSAGE_TOO_LONG":               30002,
	"TOO_MANY_ATTACHMENTS":           30003,
	"MENTION_ALL_NOT_ALLOWED":        30004,
	"GROUP_FULL":                     30005,
	"RECALL_EXPIRED":                 30007,
	"NOT_TURN_SENDER":                30008,
	"AGENT_CLEANUP_PENDING":          30009,
	"ATTACHMENT_TOO_LARGE":           30101,
	"ATTACHMENT_EXPIRED":             30102,
	"ATTACHMENT_UNAVAILABLE":         30103,
	"CONNECTOR_RESTARTED":            50001,
	"RUNTIME_NOT_FOUND":              50002,
	"RUNTIME_NOT_LOGGED_IN":          50003,
	"RUNTIME_CRASHED":                50004,
	"IDLE_TIMEOUT":                   50005,
	"MAX_DURATION_EXCEEDED":          50006,
	"PERMISSION_DENIED":              50007,
	"NO_REPLY":                       50008,
	"QUEUE_FULL":                     50009,
	"QUEUE_TIMEOUT":                  50010,
	"DELIVERY_EXPIRED":               50011,
	"ADMIN_LOGIN_FAILED":             40001,
	"PASSWORD_CHANGE_REQUIRED":       40002,
	"LAST_SUPER_ADMIN":               40003,
	"ADMIN_ROLE_REQUIRED":            40004,
	"SUPER_ADMIN_PASSWORD_SELF_ONLY": 40005,
	"NETWORK":                        50012,
	"NOT_ONLINE":                     50013,
	"RESTORE_INTERRUPTED":            50014,
	"AGENT_LIMIT_REACHED":            20018,
	"HUMAN_VERIFICATION_FAILED":      20019,
	"EMAIL_NOT_REGISTERED":           20020,
}
