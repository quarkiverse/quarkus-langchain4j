package io.quarkiverse.langchain4j.sample.chatroutes;

import io.quarkiverse.langchain4j.chatscopes.EventTransformer;
import io.quarkiverse.langchain4j.chatscopes.MessageEvent;
import io.quarkiverse.langchain4j.chatscopes.ObjectMessageEvent;
import io.quarkiverse.langchain4j.chatscopes.internal.transformers.MarkdownToAnsiTransformer;
import io.quarkiverse.langchain4j.chatscopes.ssh.PromptChange;
import org.jboss.logging.Logger;

@EventTransformer("travel-agent-ansi")
public class TravelAgentAnsiTransformers {

    @MessageEvent
    public String booking(@ObjectMessageEvent FlightBooking booking) {
        // markdown is easier than ansi codes!
        String markdown =
                "# Flight Booking\n" +
                        "**Departs**: " + booking.departureDate + " from " + booking.departureAirport + "\n" +
                        "**Destination**: " + booking.arrivalAirport + "\n" +
                        "**Returns**: " + booking.returnDate + "\n";
        return MarkdownToAnsiTransformer.convert(markdown);
    }
    // Bold Green escape sequence
    public static final String BOLD_GREEN = "\u001B[1;32m";
    // Reset escape sequence
    public static final String RESET = "\u001B[0m";

    public PromptChange prompt(PromptChange prompt) {
        return new PromptChange("[" + BOLD_GREEN + prompt + RESET + "]: ");
    }
}
