package io.quarkiverse.langchain4j.sample.chatroutes;

import io.quarkiverse.langchain4j.chatscopes.EventTransformer;
import io.quarkiverse.langchain4j.chatscopes.MessageEvent;
import io.quarkiverse.langchain4j.chatscopes.ObjectMessageEvent;
import io.quarkiverse.langchain4j.chatscopes.internal.transformers.MarkdownToAnsiTransformer;

@EventTransformer("travel-agent-ansi")
public class TravelAgentAnsiTransformers {

    @MessageEvent
    public String booking(@ObjectMessageEvent FlightBooking booking) {
        String markdown =
                "# Flight Booking\n" +
                        "**Departs**: " + booking.departureDate + " from " + booking.departureAirport + "\n" +
                        "**Destination**: " + booking.arrivalAirport + "\n" +
                        "**Returns**: " + booking.returnDate + "\n";
        return MarkdownToAnsiTransformer.convert(markdown);
    }
}
