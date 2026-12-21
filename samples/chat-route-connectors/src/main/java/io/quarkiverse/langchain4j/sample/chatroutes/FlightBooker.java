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
public class FlightBooker {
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
    public native Result<String> flightBooker(@UserMessage String message);

    @Inject
    ResponseChannel ctx;

    @Inject
    TravelAgent travelAgent;

    FlightBooking reservation = new FlightBooking();

    @Tool("Set the departure date")
    public void setDepartureDate(String date) {
        reservation.departureDate = date;
        // if you take a look at the web client, thinking events just output to the console.log
        ctx.thinking("Departure date set to " + date);

    }

    @Tool("Set the return date")
    public void setReturnDate(String date) {
        reservation.returnDate = date;
        // if you take a look at the web client, thinking events just output to the console.log
        ctx.thinking("Return date set to " + date);
    }

    @Tool("Set the departure airport")
    public void setDepartureAirport(String airport) {
        reservation.departureAirport = airport;
        // if you take a look at the web client, thinking events just output to the console.log
        ctx.thinking("Departure airport set to " + airport);
    }

    @Tool("Set the arrival airport")
    public void setArrivalAirport(String airport) {
        reservation.arrivalAirport = airport;
        // if you take a look at the web client, thinking events just output to the console.log
        ctx.thinking("Arrival airport set to " + airport);
    }

    @Tool("Show the current flight reservation")
    public void showFlightReservation() {
        ctx.objectMessage(reservation);
    }


    @Tool(value = "Book the flight", returnBehavior = ReturnBehavior.IMMEDIATE)
    public void bookFlight() throws Exception {
        ctx.message("I have collected everything I need.");
        ctx.message("I will now book the flight.");
        Thread.sleep(3000);
        ctx.message("Flight booked successfully");
        ctx.objectMessage(reservation);
        travelAgent.addBooking(reservation);

        ChatScope.pop();

        ctx.event(new PromptChange("Travel Agent"));

    }

}
