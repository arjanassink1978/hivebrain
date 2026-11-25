package io.techchamps.hivebrain.workflow;

import io.techchamps.hivebrain.agent.AgentRequest;
import io.techchamps.hivebrain.agent.AgentResult;
import io.techchamps.hivebrain.agent.AgentRuntime;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Nep-agent die per skill vaste bestanden schrijft in de werkmap, zodat de hele pipeline zonder echt taalmodel (en
 * zonder kosten) kan draaien. De unit-test-agent schrijft bewust tests zonder grenswaarden; pas de mutation-agent
 * voegt die toe.
 */
public class FakeAgentRuntime implements AgentRuntime {

    final List<AgentRequest> calls = new ArrayList<>();
    boolean failNextUnitTests;

    @Override
    public synchronized AgentResult run(AgentRequest request) {
        calls.add(request);
        try {
            String skill = request.systemPrompt();
            if (skill.contains("Functioneel ontwerp")) {
                return ok("# Ontwerp\nVerzendkosten: gratis vanaf 50 euro, anders 4,95.");
            } else if (skill.contains("Java-code")) {
                write(request, "src/main/java/demo/Shipping.java", """
                        package demo;

                        public class Shipping {
                            public double cost(double orderTotal) {
                                if (orderTotal >= 50) {
                                    return 0;
                                }
                                return 4.95;
                            }
                        }
                        """);
            } else if (skill.contains("Unit tests schrijven")) {
                write(request, "src/test/java/demo/ShippingTest.java", failNextUnitTests ? """
                        package demo;

                        import org.junit.jupiter.api.Test;

                        import static org.junit.jupiter.api.Assertions.assertEquals;

                        class ShippingTest {
                            @Test
                            void broken() {
                                assertEquals(1, 2);
                            }
                        }
                        """ : """
                        package demo;

                        import org.junit.jupiter.api.Test;

                        import static org.junit.jupiter.api.Assertions.assertEquals;
                        import static org.junit.jupiter.api.Assertions.assertThrows;

                        class ShippingTest {
                            private final Shipping shipping = new Shipping();
                            private final PriceCalculator prices = new PriceCalculator();

                            @Test
                            void freeShippingForLargeOrders() {
                                assertEquals(0, shipping.cost(100));
                            }

                            @Test
                            void shippingCostsForSmallOrders() {
                                assertEquals(4.95, shipping.cost(10));
                            }

                            @Test
                            void bigDiscount() {
                                assertEquals(480.0, prices.discountedPrice(600.0));
                            }

                            @Test
                            void negativePriceIsRejected() {
                                assertThrows(IllegalArgumentException.class, () -> prices.discountedPrice(-1));
                            }
                        }
                        """);
                failNextUnitTests = false;
            } else if (skill.contains("Frontend-code schrijven")) {
                write(request, "src/logout.js", "export function logout() { return true; }\n");
            } else if (skill.contains("Frontend-tests schrijven")) {
                write(request, "src/logout.test.js", "test('logout geeft true', () => {});\n");
            } else if (skill.contains("Componenttests")) {
                write(request, "src/test/java/demo/ComponentSmokeTest.java", """
                        package demo;

                        import org.junit.jupiter.api.Test;

                        import static org.junit.jupiter.api.Assertions.assertEquals;

                        class ComponentSmokeTest {
                            @Test
                            void priceAndShippingWorkTogether() {
                                double total = new PriceCalculator().discountedPrice(200.0);
                                assertEquals(0, new Shipping().cost(total));
                            }
                        }
                        """);
            } else if (skill.contains("RestAssured")) {
                write(request, "src/test/java/demo/FlowSmokeTest.java", """
                        package demo;

                        import org.junit.jupiter.api.Test;

                        import static org.junit.jupiter.api.Assertions.assertEquals;

                        class FlowSmokeTest {
                            @Test
                            void smallOrderPaysShipping() {
                                assertEquals(4.95, new Shipping().cost(new PriceCalculator().discountedPrice(20.0)));
                            }
                        }
                        """);
            } else if (skill.contains("Mutation-gaten")) {
                write(request, "src/test/java/demo/BoundaryTest.java", """
                        package demo;

                        import org.junit.jupiter.api.Test;

                        import static org.junit.jupiter.api.Assertions.assertEquals;

                        class BoundaryTest {
                            private final Shipping shipping = new Shipping();
                            private final PriceCalculator prices = new PriceCalculator();

                            @Test
                            void shippingBoundaryAtFifty() {
                                assertEquals(0, shipping.cost(50));
                            }

                            @Test
                            void discountBoundaries() {
                                assertEquals(400.0, prices.discountedPrice(500.0), 0.0001);
                                assertEquals(90.0, prices.discountedPrice(100.0), 0.0001);
                                assertEquals(99.0, prices.discountedPrice(99.0), 0.0001);
                                assertEquals(0.0, prices.discountedPrice(0.0), 0.0001);
                            }
                        }
                        """);
            }
            return ok("klaar");
        } catch (IOException e) {
            return AgentResult.failure(e.getMessage());
        }
    }

    private static void write(AgentRequest request, String relative, String content) throws IOException {
        Path file = request.workDir().resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private static AgentResult ok(String output) {
        return new AgentResult(true, output, "fake-model", 100, 50, 0.01, null);
    }
}
