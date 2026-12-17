package com.fraudsentinel.scoring;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;

/** Công cụ dựng fake cho unit test, không cần Spring context hay thư viện mock. */
public final class Fakes {

    private Fakes() {}

    @FunctionalInterface
    public interface Handler {
        Object handle(String method, Object[] args);
    }

    /**
     * Fake cho một interface repository: test chỉ trả lời các method nó thực sự dùng.
     * Method nào chưa khai báo thì handler nên ném lỗi, để test lộ ra ngay khi code gọi thêm method mới.
     */
    public static <R> R repository(Class<R> type, Handler handler) {
        Object proxy = Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (self, method, args) ->
                switch (method.getName()) {
                    case "toString" -> "Fake " + type.getSimpleName();
                    case "hashCode" -> System.identityHashCode(self);
                    case "equals" -> self == args[0];
                    default -> handler.handle(method.getName(), args == null ? new Object[0] : args);
                });
        return type.cast(proxy);
    }

    /** Entity không có setter (đúng quy ước); field do JPA gán như id, version thì test gán bằng reflection. */
    public static void setField(Object target, String name, Object value) {
        try {
            Field field = target.getClass().getDeclaredField(name);
            field.setAccessible(true);
            field.set(target, value);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Cannot set " + name + " on " + target.getClass().getSimpleName(), e);
        }
    }
}
