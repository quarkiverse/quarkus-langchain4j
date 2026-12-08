# Chat over SSH with Chat Scopes

This example serves a chat route over SSH with the `quarkus-langchain4j-chat-routes-ssh` extension. You SSH into the
application and chat with it from your terminal. To keep it simple there is no LLM: the route echoes back each line
you type.

Each SSH session is a conversation of its own. The `Conversation` bean is `@ChatScoped`, so every session gets its own
line counter, which is destroyed when the session ends. The route also shows who logged in, through the injected
`SecurityIdentity`, and where from, through the `SshSession` parameter, and how a route changes the prompt of the
shell.

## Running the example

```
mvn install -DskipTests
```

Then build and run the example:

```
mvn clean package
java -jar target/quarkus-app/quarkus-run.jar
```

or run it in dev mode with `mvn quarkus:dev`.

## Chatting with it

The SSH server listens on port 2222 of `localhost`. Log in with a password, `alice`/`alice` or `bob`/`bob`:

```
ssh -p 2222 alice@localhost
```

or, if you have an Ed25519 key in `~/.ssh/id_ed25519.pub`, with your key and any user name:

```
ssh -p 2222 me@localhost
```

```
 _____     _                ____ _           _
| ____|___| |__   ___      / ___| |__   __ _| |_
|  _| / __| '_ \ / _ \    | |   | '_ \ / _` | __|
| |__| (__| | | | (_) |   | |___| | | | (_| | |_
|_____\___|_| |_|\___/     \____|_| |_|\__,_|\__|

Welcome to the echo chat! Type /exit or Ctrl-C to leave.
Type "prompt <text>" to change the prompt.
[echo] hello
#1 alice (from 127.0.0.1) said: hello
[echo] how are you?
#2 alice (from 127.0.0.1) said: how are you?
[echo] /exit
```

The route can also change the prompt of the shell, by sending a `PromptChange` event. Type `prompt <text>` to try
it, and `prompt` alone to bring back the default one:

```
[echo] prompt bot>
Prompt changed to bot>
bot> hello
#1 alice (from 127.0.0.1) said: hello
bot> prompt
Prompt reset
[echo]
```

Type `/exit`, `/quit`, `Ctrl-D` or `Ctrl-C` to leave. You can also send a single message without opening a shell:

```
ssh -p 2222 alice@localhost "hello there"
```

The host key of the server is generated in the `ssh_host_key` file on the first start, and reused afterwards. If you
delete it, `ssh` warns that the host identification changed: remove the old entry with
`ssh-keygen -R "[localhost]:2222"`.

The greeting and the prompt are read from `src/main/resources/META-INF/ssh-greeting.txt` and
`src/main/resources/META-INF/ssh-prompt.txt`. The "Echo Chat" banner of the greeting is bold yellow. The prompt, `[echo]` with `echo` in green, holds ANSI escape sequences:
the file contains the ESC character itself (byte `0x1b`), as in `[ESC[32mechoESC[0m]`. To write it from a shell:
`printf '[\033[32mecho\033[0m]\n' > src/main/resources/META-INF/ssh-prompt.txt`. The rest of the configuration is in
`src/main/resources/application.properties`. See the SSH Connector section of the chat scopes
guide for all the options.
