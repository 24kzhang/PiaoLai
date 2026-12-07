package com.zys.limit;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 对返回 Result 的控制器方法限流。阈值为零时跳过该维度。
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface RateLimit {
    int windowSeconds() default 10;

    int global() default 0;

    int ip() default 0;

    int user() default 0;
}
