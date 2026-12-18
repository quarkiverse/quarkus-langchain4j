package io.quarkiverse.langchain4j.chatscopes.spi;

import io.quarkiverse.langchain4j.chatscopes.ChatRouteContext;

/**
 * SPI for chat route connectors
 */
public interface ConnectorContext {

    /**
     * The name of the connector serving the chat route invocation, such as {@code websocket} or {@code ssh}. Each
     * connector sets its own name.
     */
    String name();

    ChatRouteContext.Request request();

    ConnectorResponse response();

    public interface ConnectorResponse {
        /**
         * Send an event to the client.
         *
         * @param eventType
         * @param data
         */
        void event(String eventType, Object data);

        /**
         * finish chat message and respond to the client with current scope id
         *
         * @param scopeId
         */
        void completed(String scopeId);

        /**
         * completed, but a failure occurred
         *
         * @param msg
         */
        void failed(String msg);

        default void routeNotFound() {
            failed("RouteNotFound");
        }

        default void sessionNotActive() {
            failed("SessionNotActive");
        }

        default void serverError() {
            failed("ServerError");
        }

    }
}
