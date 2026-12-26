package com.querydoctor.rpc;

/** A request that gets an error instead of a result. The message never repeats values. */
final class RpcException extends Exception {

    static final int PARSE_ERROR = -32700;
    static final int INVALID_REQUEST = -32600;
    static final int METHOD_NOT_FOUND = -32601;
    static final int INVALID_PARAMS = -32602;
    static final int INTERNAL_ERROR = -32603;
    // The codes below are our own.
    static final int NOT_INITIALIZED = -32001;
    static final int WRONG_PROTOCOL_VERSION = -32002;
    static final int TOO_MANY_REQUESTS = -32003;
    static final int NO_CONNECTION = -32004;

    private final int code;

    RpcException(int code, String message) {
        super(message);
        this.code = code;
    }

    int code() {
        return code;
    }
}
