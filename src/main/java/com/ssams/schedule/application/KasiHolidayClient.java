package com.ssams.schedule.application;

import com.ssams.schedule.domain.HolidaySyncState;
import com.ssams.schedule.domain.HolidaySyncState.FailureCode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.ErrorHandler;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

@Component
public class KasiHolidayClient {

    private static final int MAX_RESPONSE_BYTES = 2_000_000;
    private static final int MAX_TOTAL_ITEMS = 10_000;
    private static final DateTimeFormatter API_DATE = DateTimeFormatter.BASIC_ISO_DATE;

    private final OfficialHolidayProperties properties;
    private final HttpClient httpClient;

    @Autowired
    public KasiHolidayClient(OfficialHolidayProperties properties) {
        this(
                properties,
                HttpClient.newBuilder()
                        .connectTimeout(properties.getConnectTimeout())
                        .followRedirects(HttpClient.Redirect.NEVER)
                        .build()
        );
    }

    KasiHolidayClient(OfficialHolidayProperties properties, HttpClient httpClient) {
        this.properties = properties;
        this.httpClient = httpClient;
    }

    public List<OfficialHoliday> fetchYear(int year) {
        HolidaySyncState.requireYear(year);
        if (properties.getServiceKey().isBlank()) {
            throw new ClientException(FailureCode.CONFIG_MISSING);
        }

        List<ParsedItem> allItems = new ArrayList<>();
        for (int month = 1; month <= 12; month++) {
            ParsedMonth parsedMonth = requestMonth(year, month);
            validateCompleteMonth(parsedMonth);
            allItems.addAll(parsedMonth.items());
        }
        if (new HashSet<>(allItems).size() != allItems.size()) {
            throw new ClientException(FailureCode.INCOMPLETE_RESPONSE);
        }

        Map<LocalDate, LinkedHashSet<String>> holidayNames = new LinkedHashMap<>();
        for (ParsedItem item : allItems) {
            if (item.holiday()) {
                holidayNames.computeIfAbsent(item.date(), ignored -> new LinkedHashSet<>())
                        .add(item.name());
            }
        }
        if (holidayNames.isEmpty()) {
            throw new ClientException(FailureCode.INVALID_RESPONSE);
        }

        return holidayNames.entrySet().stream()
                .map(entry -> new OfficialHoliday(
                        entry.getKey(),
                        mergeNames(entry.getValue())
                ))
                .sorted(Comparator.comparing(OfficialHoliday::date))
                .toList();
    }

    private ParsedMonth requestMonth(int year, int month) {
        try {
            URI requestUri = requestUri(year, month);
            HttpRequest request = HttpRequest.newBuilder(requestUri)
                    .timeout(properties.getRequestTimeout())
                    .header("Accept", "application/xml")
                    .GET()
                    .build();
            HttpResponse<InputStream> response = httpClient.send(
                    request,
                    HttpResponse.BodyHandlers.ofInputStream()
            );
            try (InputStream bodyStream = response.body()) {
                if (response.statusCode() < 200 || response.statusCode() >= 300) {
                    throw new ClientException(FailureCode.HTTP_ERROR);
                }
                if (bodyStream == null) {
                    throw new ClientException(FailureCode.INVALID_RESPONSE);
                }
                byte[] body = bodyStream.readNBytes(MAX_RESPONSE_BYTES + 1);
                if (body.length == 0 || body.length > MAX_RESPONSE_BYTES) {
                    throw new ClientException(FailureCode.INVALID_RESPONSE);
                }
                return parseMonth(body, year, month);
            }
        } catch (ClientException exception) {
            throw exception;
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new ClientException(FailureCode.NETWORK_ERROR);
        } catch (IOException exception) {
            throw new ClientException(FailureCode.NETWORK_ERROR);
        } catch (RuntimeException exception) {
            throw new ClientException(FailureCode.INVALID_RESPONSE);
        }
    }

    private URI requestUri(int year, int month) {
        String endpoint = properties.getEndpoint().toASCIIString();
        String separator = endpoint.contains("?") ? "&" : "?";
        String query = "ServiceKey=" + encode(properties.getServiceKey())
                + "&solYear=" + year
                + "&solMonth=" + twoDigitMonth(month);
        return URI.create(endpoint + separator + query);
    }

    private ParsedMonth parseMonth(byte[] body, int requestedYear, int requestedMonth) {
        try {
            DocumentBuilder builder = secureDocumentBuilder();
            Document document = builder.parse(new ByteArrayInputStream(body));
            Element response = document.getDocumentElement();
            if (response == null || !"response".equals(response.getTagName())) {
                throw new ClientException(FailureCode.INVALID_RESPONSE);
            }
            Element header = requiredChild(response, "header");
            String resultCode = requiredText(header, "resultCode");
            requiredText(header, "resultMsg");
            if (!"00".equals(resultCode)) {
                throw new ClientException(FailureCode.REMOTE_ERROR);
            }
            Element responseBody = requiredChild(response, "body");
            int totalCount = parseNonNegativeInt(requiredText(responseBody, "totalCount"));
            int pageNo = parsePositiveInt(requiredText(responseBody, "pageNo"));
            int numOfRows = parsePositiveInt(requiredText(responseBody, "numOfRows"));
            if (totalCount > MAX_TOTAL_ITEMS) {
                throw new ClientException(FailureCode.INVALID_RESPONSE);
            }
            List<ParsedItem> items = parseItems(responseBody, requestedYear, requestedMonth);
            if (items.size() > numOfRows) {
                throw new ClientException(FailureCode.INCOMPLETE_RESPONSE);
            }
            return new ParsedMonth(totalCount, pageNo, numOfRows, items);
        } catch (ClientException exception) {
            throw exception;
        } catch (ParserConfigurationException | SAXException | IOException exception) {
            throw new ClientException(FailureCode.INVALID_RESPONSE);
        } catch (RuntimeException exception) {
            throw new ClientException(FailureCode.INVALID_RESPONSE);
        }
    }

    private static DocumentBuilder secureDocumentBuilder()
            throws ParserConfigurationException {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
        factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        factory.setXIncludeAware(false);
        factory.setExpandEntityReferences(false);
        DocumentBuilder builder = factory.newDocumentBuilder();
        builder.setErrorHandler(new SilentErrorHandler());
        return builder;
    }

    private static List<ParsedItem> parseItems(
            Element body,
            int requestedYear,
            int requestedMonth
    ) {
        Element itemsElement = optionalChild(body, "items");
        if (itemsElement == null) {
            return List.of();
        }
        List<ParsedItem> items = new ArrayList<>();
        for (Element item : directChildren(itemsElement, "item")) {
            String rawDate = requiredText(item, "locdate");
            String rawName = requiredText(item, "dateName").strip();
            String rawHoliday = requiredText(item, "isHoliday");
            if (rawName.isEmpty() || rawName.length() > 100) {
                throw new ClientException(FailureCode.INVALID_RESPONSE);
            }
            LocalDate date;
            try {
                date = LocalDate.parse(rawDate, API_DATE);
            } catch (DateTimeParseException exception) {
                throw new ClientException(FailureCode.INVALID_RESPONSE);
            }
            if (date.getYear() != requestedYear
                    || date.getMonthValue() != requestedMonth) {
                throw new ClientException(FailureCode.INVALID_RESPONSE);
            }
            boolean holiday;
            if ("Y".equals(rawHoliday)) {
                holiday = true;
            } else if ("N".equals(rawHoliday)) {
                holiday = false;
            } else {
                throw new ClientException(FailureCode.INVALID_RESPONSE);
            }
            items.add(new ParsedItem(date, rawName, holiday));
        }
        return List.copyOf(items);
    }

    private static void validateCompleteMonth(ParsedMonth month) {
        if (month.pageNo() != 1 || month.totalCount() != month.items().size()) {
            throw new ClientException(FailureCode.INCOMPLETE_RESPONSE);
        }
    }

    private static String twoDigitMonth(int month) {
        return month < 10 ? "0" + month : Integer.toString(month);
    }

    private static String mergeNames(LinkedHashSet<String> names) {
        String merged = String.join(" / ", names);
        if (merged.length() > 100) {
            throw new ClientException(FailureCode.INVALID_RESPONSE);
        }
        return merged;
    }

    private static Element requiredChild(Element parent, String name) {
        Element child = optionalChild(parent, name);
        if (child == null) {
            throw new ClientException(FailureCode.INVALID_RESPONSE);
        }
        return child;
    }

    private static Element optionalChild(Element parent, String name) {
        Element found = null;
        NodeList children = parent.getChildNodes();
        for (int index = 0; index < children.getLength(); index++) {
            Node node = children.item(index);
            if (node instanceof Element element && name.equals(element.getTagName())) {
                if (found != null) {
                    throw new ClientException(FailureCode.INVALID_RESPONSE);
                }
                found = element;
            }
        }
        return found;
    }

    private static List<Element> directChildren(Element parent, String name) {
        List<Element> found = new ArrayList<>();
        NodeList children = parent.getChildNodes();
        for (int index = 0; index < children.getLength(); index++) {
            Node node = children.item(index);
            if (node instanceof Element element && name.equals(element.getTagName())) {
                found.add(element);
            }
        }
        return found;
    }

    private static String requiredText(Element parent, String name) {
        String value = requiredChild(parent, name).getTextContent();
        if (value == null || value.isBlank()) {
            throw new ClientException(FailureCode.INVALID_RESPONSE);
        }
        return value.strip();
    }

    private static int parsePositiveInt(String value) {
        int parsed = parseNonNegativeInt(value);
        if (parsed < 1) {
            throw new ClientException(FailureCode.INVALID_RESPONSE);
        }
        return parsed;
    }

    private static int parseNonNegativeInt(String value) {
        try {
            int parsed = Integer.parseInt(value);
            if (parsed < 0) {
                throw new ClientException(FailureCode.INVALID_RESPONSE);
            }
            return parsed;
        } catch (NumberFormatException exception) {
            throw new ClientException(FailureCode.INVALID_RESPONSE);
        }
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    public record OfficialHoliday(LocalDate date, String name) {
    }

    static final class ClientException extends RuntimeException {

        private final FailureCode failureCode;

        ClientException(FailureCode failureCode) {
            super(failureCode.name());
            this.failureCode = failureCode;
        }

        FailureCode failureCode() {
            return failureCode;
        }
    }

    private record ParsedMonth(
            int totalCount,
            int pageNo,
            int numOfRows,
            List<ParsedItem> items
    ) {
    }

    private record ParsedItem(LocalDate date, String name, boolean holiday) {
    }

    private static final class SilentErrorHandler implements ErrorHandler {

        @Override
        public void warning(SAXParseException exception) throws SAXException {
            throw exception;
        }

        @Override
        public void error(SAXParseException exception) throws SAXException {
            throw exception;
        }

        @Override
        public void fatalError(SAXParseException exception) throws SAXException {
            throw exception;
        }
    }
}
