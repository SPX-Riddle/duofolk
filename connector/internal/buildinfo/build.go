// Package buildinfo holds values set at link time.
package buildinfo

// Version is the connector version, set at link time.
var Version = "0.0.1-dev"

// PublicKeys is the JSON keyring that signs updates. Release builds inject an explicit keyring;
// development defaults never trust unsigned artifacts.
var PublicKeys = "{}"

// Development is "true" in builds that do not come from a release.
var Development = "true"
