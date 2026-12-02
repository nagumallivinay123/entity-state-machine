package dev.nagumalli.statemachine.freight;

import dev.nagumalli.statemachine.engine.Guard;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Business rules for the shipment flow. Bean names are what shipment.json refers to. */
@Configuration
public class ShipmentGuards {

    static final List<String> REQUIRED_CUSTOMS_DOCUMENTS = List.of("commercial_invoice", "packing_list", "bill_of_lading");

    @Bean
    Guard hasRoute() {
        return (shipment, payload) -> missing(shipment.data(), List.of("origin", "destination", "consignee"))
                .map(fields -> "missing " + fields);
    }

    @Bean
    Guard customsDocumentsComplete() {
        return (shipment, payload) -> {
            Object docs = shipment.data().get("documents");
            Map<?, ?> present = docs instanceof Map<?, ?> m ? m : Map.of();
            return missing(present, REQUIRED_CUSTOMS_DOCUMENTS).map(d -> "missing customs documents: " + d);
        };
    }

    private static Optional<String> missing(Map<?, ?> data, List<String> required) {
        List<String> absent = required.stream().filter(k -> {
            Object v = data.get(k);
            return v == null || "".equals(v) || Boolean.FALSE.equals(v);
        }).toList();
        return absent.isEmpty() ? Optional.empty() : Optional.of(String.join(", ", absent));
    }
}
