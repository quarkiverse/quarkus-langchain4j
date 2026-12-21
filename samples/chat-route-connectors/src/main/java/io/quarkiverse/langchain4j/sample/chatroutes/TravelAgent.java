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
import org.jboss.logging.Logger;

import java.util.ArrayList;
import java.util.List;


@ChatScoped
@RegisterAiService
public class TravelAgent {
    static Logger log = Logger.getLogger(TravelAgent.class);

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
    public native Result<String> travelAgent(@UserMessage String message);

    List<FlightBooking> bookings = new ArrayList<>();

    public void addBooking(FlightBooking booking) {
        bookings.add(booking);
    }

    @Inject
    ChatRouteContext.ResponseChannel response;

    @Tool(name = "flightReservation", value="Create a flight reservation.  Book a flight", returnBehavior = ReturnBehavior.IMMEDIATE)
    public void startReservation() {
        // The user wants to make a flight reservation so we need to have
        // a nested conversation with a different prompt.
        // The push call here set's this up, creating a child nested chat scope and setting the route to the flight prompt.
        ChatScope.push(FlightBooker.FLIGHT_RESERVATION);

        response.event(new PromptChange("Flight"));

        // This will execute the flight reservation prompt with the same user message.
        // Why do we do this?  The user message might have additional information to create the reservation
        // For instance, in the top level conversation the user might say "Book a flight to Dublin on June 10th".
        // The flight reservation prompt will need that information to start building the reservation.
        ChatRoutes.execute();
    }

    @Tool("List all flight bookings made so far.  This contains details of each flight booked.")
    public List<FlightBooking> getBookings() {
        return bookings;
    }


}
