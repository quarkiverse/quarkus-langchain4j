package io.quarkiverse.langchain4j.sample.chatroutes;

import dev.langchain4j.agent.tool.ReturnBehavior;
import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.service.Result;
import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.service.UserMessage;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkiverse.langchain4j.ToolBox;
import io.quarkiverse.langchain4j.chatscopes.ChatRoute;
import io.quarkiverse.langchain4j.chatscopes.ChatRouteContext.ResponseChannel;
import io.quarkiverse.langchain4j.chatscopes.ChatScope;
import io.quarkiverse.langchain4j.chatscopes.ChatScoped;
import io.quarkiverse.langchain4j.chatscopes.ssh.PromptChange;
import jakarta.inject.Inject;

@ChatScoped
@RegisterAiService
public interface FlightBookerPrompt {
    public static final String FLIGHT_RESERVATION = "flight-reservation";

    @SystemMessage("""
        You are a travel agent.  Chat with the customer to get the details for a flight reservation.
        When finished, book the flight.

        You will only need the following details:
        - Departure date
        - Return date
        - Departure airport
        - Arrival airport
                """)
    @ChatRoute(FLIGHT_RESERVATION)
    @ToolBox(FlightBooker.class)
    public Result<String> flightBooker(@UserMessage String message);

}
