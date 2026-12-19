package name.abuchen.portfolio.headless;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableConfigurationProperties(PortfolioProperties.class)
@EnableScheduling
public class PortfolioHeadless
{
    public static void main(String[] args)
    {
        SpringApplication.run(PortfolioHeadless.class, args);
    }
}
