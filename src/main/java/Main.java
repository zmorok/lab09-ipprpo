import com.sun.net.httpserver.HttpServer;
import config.ApplicationConfig;
import io.micrometer.prometheusmetrics.PrometheusConfig;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import model.Customer;
import model.Dish;
import notification.FailingNotificationService;
import repository.OrderRepository;
import service.OrderService;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Scanner;

public class Main {
    public static void main(String[] args) throws IOException {
        PrometheusMeterRegistry prometheusRegistry = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);

        HttpServer server = HttpServer.create(new InetSocketAddress(8081), 0);
        server.createContext("/metrics", exchange -> {
            String prometheusScrape = prometheusRegistry.scrape();
            byte[] content = prometheusScrape.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
            exchange.sendResponseHeaders(200, content.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(content);
            }
        });
        server.start();

        System.out.println("HTTP-сервер запущен.");
        System.out.println("Метрики: http://localhost:8081/metrics");
        System.out.println();

        ApplicationConfig config = ApplicationConfig.load();
        OrderRepository repository = new OrderRepository();
        OrderService orderService = new OrderService(repository, config, prometheusRegistry);
        OrderService failingNotificationService = new OrderService(
                repository, config, prometheusRegistry, new FailingNotificationService());

        Customer customer1 = new Customer(1, "Иванов", "Иван", "Иванович", "123", 10000.0);
        Customer customer2 = new Customer(2, "Дмитриев", "Дмитрий", "Дмитриевич", "321", 400.0);
        Dish dish1 = new Dish(1, "Стейк", new String[]{}, 500.0);
        Dish dish2 = new Dish(2, "Креветка", new String[]{}, 50.0);
        Dish freeDish = new Dish(3, "Бесплатный соус", new String[]{}, 0.0);

        runInitialOperations(orderService, failingNotificationService, customer1, dish1, dish2);

        Scanner scanner = new Scanner(System.in, StandardCharsets.UTF_8);
        while (true) {
            System.out.println();
            clearConsoleAnsi();
            getConfigInfo(config);
            System.out.println("Выберите действие:");
            System.out.println("1 - Успешный заказ (Стейк + Креветка)");
            System.out.println("2 - Ошибка: недостаточно средств");
            System.out.println("3 - Ошибка: пустой список блюд");
            System.out.println("4 - Ошибка: отрицательное количество товаров (-2)");
            System.out.println("5 - Ошибка: заказ с нулевой суммой (0.0)");
            System.out.println("6 - Ошибка: сумма меньше минимальной (Креветка 50.0)");
            System.out.println("7 - Сбой службы уведомлений (FailingNotificationService)");
            System.out.println("8 - Показать значения метрик");
            System.out.println("9 - Очистить консоль");
            System.out.println("0 - Выход");

            String choice = scanner.nextLine().trim();

            switch (choice) {
                case "1":
                    runSafely("Заказ (Стейк + Креветка)", () -> {
                        orderService.createOrder(customer1, List.of(dish1, dish2));
                    });
                    break;
                case "2":
                    runSafely("Недостаточно средств", () -> {
                        orderService.createOrder(customer2, List.of(dish1));
                    });
                    break;
                case "3":
                    runSafely("Пустой список блюд", () -> {
                        orderService.createOrder(customer1, List.of());
                    });
                    break;
                case "4":
                    runSafely("Отрицательное количество", () -> {
                        orderService.createOrder(customer1, dish1, -2);
                    });
                    break;
                case "5":
                    runSafely("Нулевая сумма заказа", () -> {
                        orderService.createOrder(customer1, List.of(freeDish));
                    });
                    break;
                case "6":
                    runSafely("Сумма меньше минимальной", () -> {
                        orderService.createOrder(customer1, List.of(dish2));
                    });
                    break;
                case "7":
                    runSafely("Сбой службы уведомлений", () -> {
                        failingNotificationService.createOrder(customer1, List.of(dish1));
                    });
                    break;
                case "8":
                    printRawMetrics(prometheusRegistry);
                    break;
                case "9":
                    clearConsole();
                    break;
                case "0":
                    System.out.println("Остановка сервера...");
                    server.stop(0);
                    return;
                default:
                    System.out.println("Неизвестная команда, введите 0-9.");
                    break;
            }

            System.out.print("\nНажмите Enter, чтобы продолжить...");
            scanner.nextLine();
        }
    }

    public static void clearConsoleAnsi() {
        System.out.print("\033[H\033[2J");
        System.out.flush();
    }

    private static void getConfigInfo(ApplicationConfig config) {
        System.out.printf("Конфиг: env=%s | minOrder=%.2f | delivery=%.2f | discount=%.1f%% | secretSet=%s%n",
                config.getEnvironment(), config.getMinOrderAmount(),
                config.getDeliveryCost(), config.getAdminPromoDiscount(), config.hasAdminPromoSecret());
    }

    private static void runInitialOperations(
            OrderService orderService,
            OrderService failingNotificationService,
            Customer customer,
            Dish dish1,
            Dish dish2) {
        runSafely("Операция 1 (успешный заказ)", () -> {
            orderService.createOrder(customer, List.of(dish1, dish2));
        });
        runSafely("Операция 2 (отрицательное количество)", () -> {
            orderService.createOrder(customer, dish1, -2);
        });
        runSafely("Операция 3 (отказ службы уведомлений)", () -> {
            failingNotificationService.createOrder(customer, List.of(dish1));
        });
        runSafely("Операция 4 (восстановление после ошибки)", () -> {
            orderService.createOrder(customer, List.of(dish1));
        });
    }

    private static void runSafely(String label, Runnable action) {
        try {
            action.run();
            System.out.println(label + " -> выполнено");
        } catch (RuntimeException e) {
            System.out.println(label + " -> ошибка: " + e.getMessage());
        }
    }

    private static void printRawMetrics(PrometheusMeterRegistry registry) {
        System.out.println("=== Prometheus Scrape ===");
        System.out.println(registry.scrape());
        System.out.println("=========================");
    }

    private static void clearConsole() {
        for (int i = 0; i < 40; i++) {
            System.out.println();
        }
    }
}
