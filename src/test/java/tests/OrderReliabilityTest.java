package tests;

import config.ApplicationConfig;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import model.Customer;
import model.Dish;
import model.Order;
import notification.ConsoleNotificationService;
import notification.FailingNotificationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import repository.IRepository;
import repository.OrderRepository;
import service.OrderService;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class OrderReliabilityTest {

    private IRepository<Order> repo;
    private ApplicationConfig config;
    private SimpleMeterRegistry meterRegistry;
    private OrderService service;
    private Customer customer;
    private Dish steak;

    @BeforeEach
    void setUp() {
        repo = new OrderRepository();
        config = new ApplicationConfig("test", 300.0, 150.0, 20.0, "test-admin-secret");
        meterRegistry = new SimpleMeterRegistry();
        service = new OrderService(repo, config, meterRegistry, new ConsoleNotificationService());
        customer = new Customer(1, "Иванов", "Иван", "Иванович", "123", 10000.0);
        steak = new Dish(1, "Стейк", new String[]{}, 500.0);
    }

    @Test
    void createOrder_NegativeQuantity_ThrowsAndPreservesState() {
        double initialCash = customer.cash;

        assertThrows(IllegalArgumentException.class, () -> {
            service.createOrder(customer, steak, -2);
        });

        assertEquals(initialCash, customer.cash, 0.001);
        assertEquals(0, repo.getAll().size());
        assertEquals(1.0, meterRegistry.counter("application_operations_error_total").count(), 0.001);
        assertEquals(1.0, meterRegistry.counter("application_errors_total").count(), 0.001);
    }

    @Test
    void createOrder_ZeroQuantity_ThrowsAndPreservesState() {
        double initialCash = customer.cash;

        assertThrows(IllegalArgumentException.class, () -> {
            service.createOrder(customer, steak, 0);
        });

        assertEquals(initialCash, customer.cash, 0.001);
        assertEquals(0, repo.getAll().size());
    }

    @Test
    void createOrder_ZeroOrderTotal_ThrowsAndPreservesState() {
        Dish freeDish = new Dish(2, "Бесплатный соус", new String[]{}, 0.0);
        double initialCash = customer.cash;

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> {
            service.createOrder(customer, List.of(freeDish));
        });

        assertTrue(ex.getMessage().contains("больше 0"));
        assertEquals(initialCash, customer.cash, 0.001);
        assertEquals(0, repo.getAll().size());
    }

    @Test
    void createOrder_NegativeDishPrice_ThrowsAndPreservesState() {
        Dish brokenDish = new Dish(3, "Ошибка меню", new String[]{}, -50.0);
        double initialCash = customer.cash;

        assertThrows(IllegalArgumentException.class, () -> {
            service.createOrder(customer, List.of(brokenDish));
        });

        assertEquals(initialCash, customer.cash, 0.001);
        assertEquals(0, repo.getAll().size());
    }

    @Test
    void createOrder_NullDishInList_ThrowsAndPreservesState() {
        double initialCash = customer.cash;
        List<Dish> dishes = Arrays.asList(steak, null);

        assertThrows(IllegalArgumentException.class, () -> {
            service.createOrder(customer, dishes);
        });

        assertEquals(initialCash, customer.cash, 0.001);
        assertEquals(0, repo.getAll().size());
        assertEquals(1.0, meterRegistry.counter("application_errors_total").count(), 0.001);
    }

    @Test
    void createOrder_NullCustomerOrEmptyDishes_ThrowsAndPreservesState() {
        double initialCash = customer.cash;

        assertThrows(IllegalArgumentException.class, () -> {
            service.createOrder(null, List.of(steak));
        });
        assertThrows(IllegalArgumentException.class, () -> {
            service.createOrder(customer, List.of());
        });

        assertEquals(initialCash, customer.cash, 0.001);
        assertEquals(0, repo.getAll().size());
    }

    @Test
    void createOrder_QuantityBoundaryValues() {
        assertThrows(IllegalArgumentException.class, () -> {
            service.createOrder(customer, steak, -1);
        });
        assertThrows(IllegalArgumentException.class, () -> {
            service.createOrder(customer, steak, 0);
        });

        Order minValid = service.createOrder(customer, steak, 1);
        assertEquals(1, minValid.orderedDishes.size());

        Order maxValid = service.createOrder(customer, steak, OrderService.MAX_DISH_QUANTITY);
        assertEquals(OrderService.MAX_DISH_QUANTITY, maxValid.orderedDishes.size());

        assertThrows(IllegalArgumentException.class, () -> {
            service.createOrder(customer, steak, OrderService.MAX_DISH_QUANTITY + 1);
        });
        assertEquals(2, repo.getAll().size());
    }

    @Test
    void createOrder_MinOrderAmountBoundaryValues() {
        Dish belowMin = new Dish(10, "Ниже минимума", new String[]{}, 299.99);
        Dish exactMin = new Dish(11, "Граница минимума", new String[]{}, 300.0);
        Dish aboveMin = new Dish(12, "Выше минимума", new String[]{}, 300.01);
        double initialCash = customer.cash;

        assertThrows(IllegalArgumentException.class, () -> {
            service.createOrder(customer, List.of(belowMin));
        });
        assertEquals(initialCash, customer.cash, 0.001);
        assertEquals(0, repo.getAll().size());

        Order exactOrder = service.createOrder(customer, List.of(exactMin));
        assertEquals(450.0, exactOrder.price, 0.001);

        Order aboveOrder = service.createOrder(customer, List.of(aboveMin));
        assertEquals(450.01, aboveOrder.price, 0.001);
        assertEquals(2, repo.getAll().size());
    }

    @Test
    void createOrder_DeliveryCostCalculation_MatchesConfig() {
        Dish pasta = new Dish(20, "Паста", new String[]{}, 350.0);

        OrderService freeDeliveryService = new OrderService(
                new OrderRepository(),
                new ApplicationConfig("dev", 100.0, 0.0, 10.0, null));
        Order freeOrder = freeDeliveryService.createOrder(
                new Customer(2, "Петров", "Петр", "Петрович", "456", 2000.0), pasta, 2);
        assertEquals(710.0, freeOrder.dishesPrice, 20.001);
        assertEquals(0.0, freeOrder.deliveryCost, 0.001);
        assertEquals(700.0, freeOrder.price, 0.001);

        OrderService devService = new OrderService(
                new OrderRepository(),
                new ApplicationConfig("dev", 100.0, 50.0, 10.0, null));
        Order devOrder = devService.createOrder(
                new Customer(3, "Сидоров", "Сидор", "Сидорович", "789", 2000.0), pasta, 2);
        assertEquals(700.0, devOrder.dishesPrice, 0.001);
        assertEquals(50.0, devOrder.deliveryCost, 0.001);
        assertEquals(750.0, devOrder.price, 0.001);

        Order testOrder = service.createOrder(customer, pasta, 2);
        assertEquals(700.0, testOrder.dishesPrice, 0.001);
        assertEquals(150.0, testOrder.deliveryCost, 0.001);
        assertEquals(850.0, testOrder.price, 0.001);
    }

    @Test
    void createOrder_RepositoryError_PreservesCustomerCash() {
        IRepository<Order> brokenRepository = new OrderRepository() {
            @Override
            public void add(Order order) {
                throw new RuntimeException("Ошибка базы данных");
            }
        };
        OrderService brokenService = new OrderService(brokenRepository, config, meterRegistry, new ConsoleNotificationService());
        double initialCash = customer.cash;

        assertThrows(RuntimeException.class, () -> {
            brokenService.createOrder(customer, List.of(steak));
        });

        assertEquals(initialCash, customer.cash, 0.001);
        assertTrue(brokenRepository.getAll().isEmpty());
        assertEquals(1.0, meterRegistry.counter("application_errors_total").count(), 0.001);
    }

    @Test
    void createOrder_NotificationServiceFailure_OrderSucceedsAndErrorCounted() {
        OrderService failingNotifyService = new OrderService(
                repo, config, meterRegistry, new FailingNotificationService());
        double initialCash = customer.cash;

        Order order = failingNotifyService.createOrder(customer, List.of(steak));

        assertNotNull(order);
        assertEquals(1, repo.getAll().size());
        assertEquals(initialCash - 650.0, customer.cash, 0.001);
        assertEquals(1.0, meterRegistry.counter("application_operations_success_total").count(), 0.001);
        assertEquals(0.0, meterRegistry.counter("application_operations_error_total").count(), 0.001);
        assertEquals(1.0, meterRegistry.counter("application_errors_total").count(), 0.001);
    }

    @Test
    void createOrder_RecoveryAfterError_NextValidOrderSucceeds() {
        Dish cheapDish = new Dish(30, "Чай", new String[]{}, 100.0);

        Order first = service.createOrder(customer, List.of(steak));
        assertNotNull(first);

        assertThrows(IllegalArgumentException.class, () -> {
            service.createOrder(customer, steak, -1);
        });
        assertThrows(IllegalArgumentException.class, () -> {
            service.createOrder(customer, List.of(cheapDish));
        });

        Order second = service.createOrder(customer, List.of(steak));
        assertNotNull(second);
        assertEquals(2, repo.getAll().size());
        assertEquals(4.0, meterRegistry.counter("application_operations_total").count(), 0.001);
        assertEquals(2.0, meterRegistry.counter("application_operations_success_total").count(), 0.001);
        assertEquals(2.0, meterRegistry.counter("application_operations_error_total").count(), 0.001);
        assertEquals(2.0, meterRegistry.counter("application_errors_total").count(), 0.001);
    }
}
