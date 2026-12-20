package com.chanyuan;

import com.chanyuan.config.AppProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;

@SpringBootApplication
@EnableConfigurationProperties(AppProperties.class)
public class ChanyuanApplication {
    private static final Logger log = LoggerFactory.getLogger(ChanyuanApplication.class);

    public static void main(String[] args) {
        // args 会作为最高优先级的属性源传入，因此 --server.port=8090 等参数原生生效
        SpringApplication.run(ChanyuanApplication.class, args);
    }

    /** 打印最终生效的端口等配置，方便直接确认 --server.port=8090 是否起作用 */
    @Bean
    ApplicationRunner startupInfo(Environment env, AppProperties props) {
        return args -> log.info("婵娟已就绪：端口 {}，曲库 {}，房间菜单口令 {}",
                env.getProperty("local.server.port", env.getProperty("server.port", "8080")),
                props.getMusicRoot(), props.getSecretCode());
    }
}
