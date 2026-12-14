package service;

import config.ApplicationConfig;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import model.Customer;
import model.Dish;
import model.Order;
import notification.ConsoleNotificationService;
import notification.NotificationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import repository.IRepository;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

public class OrderService {
    public static final int MAX_DISH_QUANTITY = 10;

    private static final Logger logger = LoggerFactory.getLogger(OrderService.class);

    private final IRepository<Order> repository;
    private final ApplicationConfig config;
    private final NotificationService notificationService;

    private final Counter totalOperationsCounter;
    private final Counter successOperationsCounter;
    private final Counter errorOperationsCounter;
    private final Counter totalErrorsCounter;
    private final Counter dishesOrderedCounter;
    private final Counter revenueCounter;

    public OrderService(IRepository<Order> repository, ApplicationConfig config) {
        this(repository, config, new SimpleMeterRegistry(), new ConsoleNotificationService());
    }

    public OrderService(IRepository<Order> repository, ApplicationConfig config, MeterRegistry meterRegistry) {
        this(repository, config, meterRegistry, new ConsoleNotificationService());
    }

    public OrderService(
            IRepository<Order> repository,
            ApplicationConfig config,
            MeterRegistry meterRegistry,
            NotificationService notificationService) {
        this.repository = Objects.requireNonNull(repository, "repository не может быть null");
        this.config = Objects.requireNonNull(config, "config не может быть null");
        Objects.requireNonNull(meterRegistry, "meterRegistry не может быть null");
        this.notificationService = Objects.requireNonNull(notificationService, "notificationService не может быть null");

        this.totalOperationsCounter = Counter.builder("application_operations_total")
                .description("Общее количество попыток оформления заказа")
                .register(meterRegistry);

        this.successOperationsCounter = Counter.builder("application_operations_success_total")
                .description("Количество успешно оформленых заказов")
                .register(meterRegistry);

        this.errorOperationsCounter = Counter.builder("application_operations_error_total")
                .description("Количество ошибок при оформлении заказов")
                .register(meterRegistry);

        this.totalErrorsCounter = Counter.builder("application_errors_total")
                .description("Общее количество ошибок приложения")
                .register(meterRegistry);

        this.dishesOrderedCounter = Counter.builder("food_delivery_dishes_ordered_total")
                .description("Общее количество заказанных блюд в системе доставки еды")
                .register(meterRegistry);

        this.revenueCounter = Counter.builder("food_delivery_revenue_total")
                .description("Общая выручка от успешно оформленных заказов доставки еды")
                .register(meterRegistry);
    }

    public Order createOrder(Customer customer, Dish dish, int quantity) {
        if (dish == null || quantity <= 0 || quantity > MAX_DISH_QUANTITY) {
            totalOperationsCounter.increment();
            Object customerId = customer == null ? "null" : customer.id;
            logger.info("Начало оформления заказа [env={}, customer={}, quantity={}]",
                    config.getEnvironment(), customerId, quantity);
            if (dish == null) {
                throw validationError("Блюдо не указано", "Отказ оформления заказа: блюдо равно null");
            }
            if (quantity <= 0) {
                throw validationError(
                        "Количество товаров должно быть положительным: " + quantity,
                        "Отказ оформления заказа: недопустимое количество товаров ({})",
                        quantity);
            }
            throw validationError(
                    String.format("Количество товаров (%d) превышает максимум (%d)", quantity, MAX_DISH_QUANTITY),
                    "Отказ оформления заказа: превышен лимит количества ({} > {})",
                    quantity,
                    MAX_DISH_QUANTITY);
        }

        List<Dish> dishes = new ArrayList<>(quantity);
        for (int i = 0; i < quantity; i++) {
            dishes.add(dish);
        }
        return createOrder(customer, dishes);
    }

    public Order createOrder(Customer customer, List<Dish> dishes) {
        totalOperationsCounter.increment();
        Object customerId = customer == null ? "null" : customer.id;
        Integer dishCount = dishes == null ? null : dishes.size();
        logger.info("Начало оформления заказа [env={}, customer={}, dishes={}]",
                config.getEnvironment(), customerId, dishCount);

        if (customer == null || dishes == null || dishes.isEmpty()) {
            throw validationError(
                    "Данные заказа заполнены неверно",
                    "Отказ оформления заказа: некорректные входные данные (customer={}, dishes={})",
                    customerId,
                    dishCount);
        }

        if (dishes.size() > MAX_DISH_QUANTITY) {
            throw validationError(
                    String.format("Количество товаров (%d) превышает максимум (%d)", dishes.size(), MAX_DISH_QUANTITY),
                    "Отказ оформления заказа: превышен лимит количества блюд ({} > {})",
                    dishes.size(),
                    MAX_DISH_QUANTITY);
        }

        double dishesPrice = 0;
        for (Dish dish : dishes) {
            if (dish == null) {
                throw validationError(
                        "Список блюд содержит пустой элемент",
                        "Отказ оформления заказа: обнаружено блюдо со значением null");
            }
            if (Double.isNaN(dish.price) || Double.isInfinite(dish.price) || dish.price < 0) {
                throw validationError(
                        "Стоимость блюда не может быть отрицательной: " + dish.price,
                        "Отказ оформления заказа: некорректная цена блюда ({}) у '{}'",
                        dish.price,
                        dish.name);
            }
            dishesPrice += dish.price;
        }

        if (dishesPrice <= 0) {
            throw validationError(
                    "Сумма заказа должна быть больше 0",
                    "Отказ оформления заказа: заказ с нулевой суммой ({})",
                    dishesPrice);
        }

        double minOrderAmount = config.getMinOrderAmount();
        if (dishesPrice < minOrderAmount) {
            throw validationError(
                    String.format("Сумма блюд (%.2f) меньше допустимой минимальной суммы (%.2f)",
                            dishesPrice, minOrderAmount),
                    "Отказ оформления заказа в окружении {}: сумма блюд ({}) меньше минимальной суммы заказа ({}).",
                    config.getEnvironment(),
                    dishesPrice,
                    minOrderAmount);
        }

        double deliveryCost = config.getDeliveryCost();
        double totalPrice = dishesPrice + deliveryCost;

        if (customer.cash < totalPrice) {
            throw validationError(
                    String.format(
                            "Не хватает средств (%.2f) для оплаты заказа на итоговую сумму %.2f (блюда %.2f + доставка %.2f)",
                            customer.cash, totalPrice, dishesPrice, deliveryCost),
                    "Недостаточно средств у клиента {}. Баланс: {}, итоговая сумма (блюда + доставка): {}",
                    customer.id,
                    customer.cash,
                    totalPrice);
        }

        int id = repository.getMaxId() + 1;
        Order order = new Order(id, customer.id, dishes, deliveryCost);

        try {
            repository.add(order);
        } catch (RuntimeException e) {
            errorOperationsCounter.increment();
            totalErrorsCounter.increment();
            logger.error("Ошибка сохранения заказа клиента {}: {}", customer.id, e.getMessage());
            throw e;
        }

        customer.cash -= totalPrice;
        successOperationsCounter.increment();
        dishesOrderedCounter.increment(dishes.size());
        revenueCounter.increment(totalPrice);
        logger.info(
                "Заказ №{} успешно оформлен [env={}]. Клиент: {}, блюда: {}, доставка: {}, итого: {}",
                order.id,
                config.getEnvironment(),
                customer.id,
                order.dishesPrice,
                order.deliveryCost,
                order.price);

        try {
            notificationService.sendNotification(
                    String.format("Заказ №%d на сумму %.2f оформлен", order.id, order.price));
        } catch (RuntimeException e) {
            totalErrorsCounter.increment();
            logger.error("Ошибка отправки уведомления по заказу №{}: {}", order.id, e.getMessage());
        }

        return order;
    }

    private IllegalArgumentException validationError(String message, String logPattern, Object... args) {
        errorOperationsCounter.increment();
        totalErrorsCounter.increment();
        logger.warn(logPattern, args);
        return new IllegalArgumentException(message);
    }

    public Order applyAdminPromoCode(Order order, Customer customer, String promoCode, String providedSecret) {
        if (order == null || customer == null || promoCode == null || promoCode.isBlank()) {
            throw new IllegalArgumentException("Параметры применения административного промокода заполнены неверно");
        }
        if (order.promoApplied) {
            throw new IllegalStateException("Промокод уже применен к заказу №" + order.id);
        }
        if (!config.hasAdminPromoSecret()) {
            logger.warn("Отказано в применении административного промокода к заказу №{}: секрет не задан", order.id);
            throw new SecurityException("Административный секрет не настроен в окружении");
        }
        if (!config.isValidAdminSecret(providedSecret)) {
            logger.warn("Отказано в применении административного промокода к заказу №{}: передан неверный секрет", order.id);
            throw new SecurityException("Отказано: неверный секрет для административного промокода");
        }

        double discountPercent = config.getAdminPromoDiscount();
        double discountAmount = order.price * (discountPercent / 100.0);
        order.price -= discountAmount;
        customer.cash += discountAmount;
        order.promoApplied = true;
        order.promoCode = promoCode.trim();

        logger.info(
                "Административный промокод '{}' ({}%) применен к заказу №{}. Итоговая стоимость: {}",
                order.promoCode,
                discountPercent,
                order.id,
                order.price);

        return order;
    }

    public ApplicationConfig getConfig() {
        return config;
    }

    public String testMethod() {
        StringBuilder sb = new StringBuilder("String var2 =");

        for (int i = 1; i < 5; i++) {
            sb.append(" ").append(i);
        }

        return sb.toString();
    }

    private void invokeBuild() {
        return;
    }
}
