package io.quarkiverse.langchain4j.test.toolapproval;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import jakarta.enterprise.context.ApplicationScoped;

import dev.langchain4j.agent.tool.Tool;

@ApplicationScoped
public class BankTools {

    static final List<String> CALLS = new CopyOnWriteArrayList<>();

    @Tool("Returns the balance of the account")
    public String getBalance() {
        CALLS.add("getBalance");
        return "1250 EUR";
    }

    @Tool(value = "Transfers money to another account", requiresApproval = true)
    public String transferMoney(String recipient, int amount) {
        CALLS.add("transferMoney");
        return "Transferred " + amount + " EUR to " + recipient;
    }
}
