package com.duofolk.common.core.protocol;

/** Fixed product identifiers shared with the web client and connector (see protocol/product.json). */
public final class Product {
    private Product() {}

    public static final String NAME = "duofolk";
    public static final String PROTOCOL_VERSION = "0.0.4";
    public static final String ENV_PREFIX = "DUOFOLK_";
    public static final String CONNECTOR_TOKEN_PREFIX = "dfc_";
    public static final String AGENT_TOKEN_PREFIX = "dfa_";
    public static final String TICKET_PREFIX = "dft_";
    public static final String CLIENT_NAME = "duofolk-connector";
    public static final String AGENT_TOKEN_ENV = ENV_PREFIX + "AGENT_TOKEN";
    public static final String BASE_URL_ENV = ENV_PREFIX + "BASE_URL";
}
