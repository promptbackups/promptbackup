package com.kvn.promptstore.prompt;

import java.util.List;

/**
 * Made-up conversations with known changes of topic, to test where chapters are suggested: each chat's topic is the
 * truth the split is checked against.
 */
final class ChapterConversations {

    /** A question, its answer, and the topic it belongs to. */
    record Chat(String topic, String question, String answer) {
    }

    private ChapterConversations() {
    }

    /** The questions where a new topic starts, 1-based. */
    static List<Integer> topicStarts(List<Chat> chats) {
        return java.util.stream.IntStream.range(0, chats.size())
                .filter(i -> i == 0 || !chats.get(i).topic().equals(chats.get(i - 1).topic()))
                .mapToObj(i -> i + 1).toList();
    }

    /** The chats as the split reads them. */
    static List<ChapterSplit.Turn> turns(List<Chat> chats) {
        return chats.stream().map(c -> new ChapterSplit.Turn(c.question(), c.answer())).toList();
    }

    /** Building a small orders API: Docker, the database schema, REST endpoints, Kubernetes. */
    static final List<Chat> API = List.of(
            new Chat("docker",
                    "How do I run PostgreSQL in Docker for local development?",
                    "Use the official postgres image. Run docker run with a name, a password in POSTGRES_PASSWORD, a " +
                    "published port such as 5432 and a named volume for /var/lib/postgresql/data, so the data " +
                    "survives when the container is removed. Pin the image tag, for example postgres:17-alpine, so " +
                    "every developer gets the same version."),
            new Chat("docker",
                    "Should I use Docker Compose instead of a long docker run command?",
                    "Yes. A compose file keeps the container settings in the repository: the image, the ports, the " +
                    "volume and the environment. docker compose up -d starts it, docker compose down stops it, and " +
                    "adding a second service such as pgAdmin is a few lines. Compose also creates a network, so " +
                    "containers reach each other by service name."),
            new Chat("docker",
                    "My container restarts in a loop. How do I see why?",
                    "Read the container logs with docker compose logs db. A restart loop usually means the entrypoint" +
                    " fails: a missing POSTGRES_PASSWORD, a volume created by another major version, or a port " +
                    "already in use. docker inspect shows the exit code and the restart policy of the container."),
            new Chat("docker",
                    "How do I keep the volume when I rebuild the containers?",
                    "Named volumes outlive containers. docker compose down keeps them; only docker compose down -v " +
                    "removes them. Back up a volume with a throwaway container that mounts it and writes a tar " +
                    "archive, and never mount the same data directory into two database containers at once."),
            new Chat("schema",
                    "Now the database schema: what tables does an orders API need?",
                    "Start with customer, product, orders and order_line. An order belongs to a customer; an order " +
                    "line points to an order and a product, with a quantity and the unit price at the time of the " +
                    "order. Keep money in numeric columns, never floating point, and give every table a primary key " +
                    "and created_at."),
            new Chat("schema",
                    "Which indexes should I add to the orders and order_line tables?",
                    "Index the foreign keys: orders.customer_id and order_line.order_id, since PostgreSQL does not " +
                    "index them for you. Add an index on orders.created_at if the list of recent orders is common. " +
                    "Check the plans with EXPLAIN ANALYZE and drop indexes that no query uses, because each index " +
                    "slows down inserts."),
            new Chat("schema",
                    "How do I change the schema later without losing rows?",
                    "Use migrations, numbered SQL files applied in order by a tool such as Flyway. Add columns as " +
                    "nullable or with a default, backfill in batches, and only then add a NOT NULL constraint. Never " +
                    "edit a migration that already ran on a shared database: write a new one instead."),
            new Chat("schema",
                    "Is a status column on orders better than a separate status table?",
                    "A text column with a CHECK constraint listing the allowed statuses is simple and fast. A " +
                    "separate table helps when statuses carry their own data or change often. Either way, keep the " +
                    "status history in an order_event table if you need to know when an order moved from paid to " +
                    "shipped."),
            new Chat("rest",
                    "Let us write the REST endpoints in Spring Boot. How do I structure the controller?",
                    "Create an OrderController annotated with @RestController and @RequestMapping(\"/api/orders\"). " +
                    "Keep it thin: map requests to a service, return records as JSON, and let the service hold the " +
                    "transactions. GET by id, GET with paging, POST to create and PATCH to change the status cover " +
                    "the first version of the endpoints."),
            new Chat("rest",
                    "How do I validate the request body in a Spring controller?",
                    "Add spring-boot-starter-validation, annotate the request record fields with @NotNull, @Positive " +
                    "or @Size, and put @Valid before the @RequestBody parameter. Invalid requests then fail with 400 " +
                    "before your code runs. A @RestControllerAdvice can turn the errors into a ProblemDetail response" +
                    " with a clear message per field."),
            new Chat("rest",
                    "What HTTP status should the endpoint return when an order is not found?",
                    "Return 404 Not Found with a ProblemDetail body. Throw a small exception from the service and map" +
                    " it once in the controller advice, so every endpoint answers the same way. Use 409 Conflict when" +
                    " the order exists but its status does not allow the change, for example cancelling a shipped " +
                    "order."),
            new Chat("rest",
                    "How do I test these endpoints?",
                    "Use @SpringBootTest with MockMvc or the RestTestClient and a real PostgreSQL from " +
                    "Testcontainers. Each test posts JSON to the endpoint and checks the status and the response " +
                    "fields. Test the validation errors and the 404 too, not only the happy path of the controller."),
            new Chat("k8s",
                    "Finally, how do I deploy the API to Kubernetes?",
                    "Build a container image of the application, push it to a registry, and write a Deployment with " +
                    "two replicas, resource requests and limits, and readiness and liveness probes on the actuator " +
                    "health endpoints. A Service of type ClusterIP exposes the pods inside the cluster."),
            new Chat("k8s",
                    "Where do the database password and settings go in Kubernetes?",
                    "Put the password in a Secret and the other settings in a ConfigMap, and pass both to the pod as " +
                    "environment variables. Never bake them into the image. Rotate the Secret by updating it and " +
                    "restarting the Deployment with kubectl rollout restart."),
            new Chat("k8s",
                    "How do I expose the service outside the cluster with HTTPS?",
                    "Add an Ingress with a host name and a TLS section, and let cert-manager request the certificate." +
                    " The ingress controller terminates HTTPS and forwards plain HTTP to the Service. Check the rules" +
                    " with kubectl describe ingress when requests do not reach the pods."),
            new Chat("k8s",
                    "How do I roll back a bad release in Kubernetes?",
                    "kubectl rollout undo deployment/orders-api goes back to the previous ReplicaSet. kubectl rollout" +
                    " history lists the revisions. Keep the readiness probe strict so a broken release never receives" +
                    " traffic, and the rollout stops on its own before all pods are replaced."));

    /** Ten days in Japan: flights and the visa, Kyoto, food, the budget. */
    static final List<Chat> TRIP = List.of(
            new Chat("flights",
                    "What is the cheapest time of year to fly from Delhi to Tokyo?",
                    "Fares from Delhi to Tokyo are usually lowest from mid January to early March and in June, " +
                    "outside cherry blossom season and the autumn colours. Book about two to three months ahead, " +
                    "compare Haneda and Narita, and look at one-stop flights through Bangkok or Singapore, which are " +
                    "often cheaper than direct flights."),
            new Chat("flights",
                    "Do Indian citizens need a visa for Japan?",
                    "Yes, Indian passport holders need a visa, but Japan offers an eVisa for short tourist stays. " +
                    "Apply online with your passport, flight booking, bank statements and an itinerary. Processing " +
                    "takes about a week; apply at least a month before the flight to be safe."),
            new Chat("flights",
                    "Is it worth paying for a seat with more legroom on a long flight?",
                    "On a flight of seven or more hours, an exit row or premium economy seat can be worth it if you " +
                    "are tall or want to sleep. Check the seat map before paying, since some exit rows do not " +
                    "recline, and compare the price with an upgrade bid offered by the airline."),
            new Chat("kyoto",
                    "Where should we stay in Kyoto for four nights?",
                    "Stay near Kyoto Station for easy trains, or in Gion and Higashiyama to walk to temples in the " +
                    "early morning. Shijo and Karasuma are central with many restaurants. A ryokan for one or two of " +
                    "the nights gives you tatami rooms, an onsen bath and a kaiseki dinner."),
            new Chat("kyoto",
                    "What is a ryokan like, and what are the rules?",
                    "A ryokan is a traditional inn: you take off your shoes at the entrance, wear the yukata " +
                    "provided, sleep on futons laid out on tatami and bathe in a shared onsen after washing at the " +
                    "taps. Dinner and breakfast are often included and served at fixed times, so tell the ryokan when" +
                    " you will arrive."),
            new Chat("kyoto",
                    "Which temples in Kyoto are best early in the morning?",
                    "Fushimi Inari opens all day and is empty at sunrise, Kiyomizu-dera opens at six, and the " +
                    "Arashiyama bamboo grove is quiet before eight. Visit Kinkaku-ji when it opens at nine, then walk" +
                    " the Philosopher's Path towards Ginkaku-ji while the tour buses are still on the road."),
            new Chat("kyoto",
                    "Can we do a day trip from Kyoto to Nara?",
                    "Yes, Nara is 45 minutes from Kyoto by the Kintetsu or JR line. See Todai-ji with its great " +
                    "bronze Buddha, the deer of Nara Park and Kasuga Taisha. Start early, because the temples and the" +
                    " park fill up with groups by late morning."),
            new Chat("food",
                    "What vegetarian food can we find in Japan?",
                    "Look for shojin ryori, the Buddhist temple cuisine of Kyoto, which is fully vegetarian. Many " +
                    "dishes hide fish stock called dashi, so ask for food without dashi or use a vegetarian card in " +
                    "Japanese. Chains such as CoCo Ichibanya have a vegetarian curry menu, and convenience stores " +
                    "sell onigiri with plum or kelp."),
            new Chat("food",
                    "Is sushi from the conveyor belt restaurants any good?",
                    "Conveyor belt sushi is cheap, quick and often fresh, with plates priced by colour. Chains like " +
                    "Sushiro and Kura use tablets to order, so you can ask for egg, cucumber or inari sushi made " +
                    "fresh. For the best sushi, book a counter restaurant at lunch, when the set menus cost far less " +
                    "than dinner."),
            new Chat("food",
                    "How do we order at a ramen shop with a ticket machine?",
                    "Put cash in the ticket machine, press the button for the ramen you want, hand the ticket to the " +
                    "staff and say how firm you want the noodles. Photos usually sit beside the buttons. Extra " +
                    "toppings such as egg or nori are separate buttons on the same machine."),
            new Chat("budget",
                    "Should we buy the Japan Rail Pass for Tokyo, Kyoto and Osaka?",
                    "The seven-day Japan Rail Pass now costs about 50,000 yen, so it pays off only with long journeys" +
                    " such as Tokyo to Hiroshima and back. For Tokyo, Kyoto and Osaka alone, single shinkansen " +
                    "tickets are usually cheaper. Load an IC card such as Suica for local trains, buses and " +
                    "convenience stores."),
            new Chat("budget",
                    "What daily budget should we plan for two people?",
                    "Plan about 25,000 to 35,000 yen a day for two: a business hotel or a mid-range room, two meals " +
                    "out, local transport and entry fees. A ryokan night with dinner raises that day to 40,000 or " +
                    "more. Keep some cash, since smaller restaurants and temples may not take cards."),
            new Chat("budget",
                    "How much cash should we carry, and where do we get yen?",
                    "Withdraw yen from 7-Eleven or Japan Post ATMs, which accept foreign cards, and carry about " +
                    "20,000 yen at a time. Cards work in hotels, chains and department stores, but many small shops, " +
                    "shrines and ticket machines only take cash. Exchange a little money before the flight for the " +
                    "first day."));

    /** Thermodynamics revision: one topic all through. */
    static final List<Chat> PHYSICS = List.of(
            new Chat("thermo",
                    "What does the first law of thermodynamics say?",
                    "The first law says energy is conserved: the change in the internal energy of a system equals the" +
                    " heat added to the system minus the work the system does. Heat and work are two ways energy " +
                    "crosses the boundary of the system."),
            new Chat("thermo",
                    "How is work calculated when a gas expands?",
                    "For a gas expanding against a pressure, the work is the integral of pressure over the change in " +
                    "volume. At constant pressure that is pressure times the change in volume. In an isothermal " +
                    "expansion of an ideal gas the work is nRT times the natural log of the volume ratio, and the " +
                    "heat added equals that work."),
            new Chat("thermo",
                    "What is entropy in simple words?",
                    "Entropy measures how many microscopic arrangements match the macroscopic state of a system. Heat" +
                    " flowing into a system at a temperature raises its entropy by the heat divided by the " +
                    "temperature. The entropy of an isolated system never decreases, which is the second law of " +
                    "thermodynamics."),
            new Chat("thermo",
                    "Why can no heat engine be 100 percent efficient?",
                    "A heat engine takes heat from a hot reservoir, turns part of it into work and must reject the " +
                    "rest of the heat to a cold reservoir, otherwise the entropy of the system and its surroundings " +
                    "would decrease. The Carnot efficiency, one minus the cold temperature over the hot temperature, " +
                    "is the upper limit."),
            new Chat("thermo",
                    "How does a refrigerator relate to a heat engine?",
                    "A refrigerator is a heat engine run backwards: work is done on the system to move heat from the " +
                    "cold inside to the warmer room. Its coefficient of performance is the heat removed divided by " +
                    "the work, and the second law says the heat cannot flow from cold to hot on its own without that " +
                    "work."),
            new Chat("thermo",
                    "What is the difference between heat and temperature?",
                    "Temperature measures the average kinetic energy of the particles of a system, while heat is " +
                    "energy in transit because of a temperature difference. A bath of warm water holds more internal " +
                    "energy than a cup of hot water even at a lower temperature, so it can give more heat."),
            new Chat("thermo",
                    "What happens to entropy when ice melts?",
                    "Melting ice absorbs latent heat at a constant temperature of zero degrees Celsius, so its " +
                    "entropy rises by the latent heat divided by the temperature in kelvin. The liquid has more " +
                    "possible arrangements of its molecules than the ordered crystal, which matches the higher " +
                    "entropy of the system."),
            new Chat("thermo",
                    "Can you explain an adiabatic process?",
                    "In an adiabatic process no heat crosses the boundary of the system, so the change in internal " +
                    "energy equals the work done on the gas. Compressing a gas adiabatically raises its temperature; " +
                    "letting it expand adiabatically cools it, which is why air cools as it rises in the atmosphere."));
}
