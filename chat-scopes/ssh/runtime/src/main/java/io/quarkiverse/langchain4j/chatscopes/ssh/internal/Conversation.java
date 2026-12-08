package io.quarkiverse.langchain4j.chatscopes.ssh.internal;

/**
 * The chat scopes of the conversation of an SSH session.
 */
class Conversation {

    /**
     * The scope the next line continues, null before the first line.
     */
    String scopeId;

    /**
     * The top level scope, destroyed when the session ends.
     */
    String topScopeId;

    void update(SshChatRouteContext ctx) {
        if (ctx.newConversation() != null) {
            scopeId = ctx.newConversation();
            topScopeId = ctx.newConversation();
        }
        if (ctx.scopeId() != null) {
            scopeId = ctx.scopeId();
            topScopeId = ctx.topScopeId();
        }
    }
}
