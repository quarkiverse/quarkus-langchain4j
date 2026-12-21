package io.quarkiverse.langchain4j.sample.chatroutes;

import dev.langchain4j.agent.tool.ReturnBehavior;
import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.service.Result;
import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.service.UserMessage;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkiverse.langchain4j.ToolBox;
import io.quarkiverse.langchain4j.chatscopes.ChatRouteContext;
import io.quarkiverse.langchain4j.chatscopes.ChatRoutes;
import io.quarkiverse.langchain4j.chatscopes.ChatScope;
import io.quarkiverse.langchain4j.chatscopes.ChatScoped;
import io.quarkiverse.langchain4j.chatscopes.DefaultChatRoute;
import io.quarkiverse.langchain4j.chatscopes.ssh.PromptChange;
import jakarta.inject.Inject;

import java.util.ArrayList;
import java.util.List;


@ChatScoped
@RegisterAiService
public interface TravelAgentPrompt {

    @SystemMessage("""
            You are a travel agent that can book flight reservations and view previous bookings.

            If the user wants to create a flight reservation or book a flight, use the "flightReservation" tool.
            The user can also view previous flight bookings.

            # Examples
            User: Book a flight
            Action: Call the "flightReservation" tool

            User: I want to book a flight to Tokyo.
            Action: Call the "flightReservation" tool
            """)
    @DefaultChatRoute
    @ToolBox(TravelAgent.class)
    public Result<String> travelAgent(@UserMessage String message);
}
