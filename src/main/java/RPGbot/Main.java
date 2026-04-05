package RPGbot;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.Proxy.Type;
import okhttp3.OkHttpClient;
import org.telegram.telegrambots.longpolling.TelegramBotsLongPollingApplication;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;

public class Main {
    public static void main(String[] args) {
        try {
            String botToken = "8683264536:AAEFZ7M2uI2-S4RrnXc_kXYTtN__mD93uFA";
            Proxy proxy = new Proxy(Type.SOCKS, new InetSocketAddress("127.0.0.1", 10808));
            TelegramBotsLongPollingApplication botsApplication = new TelegramBotsLongPollingApplication(ObjectMapper::new, () -> (new OkHttpClient.Builder()).proxy(proxy).build());
            botsApplication.registerBot(botToken, new RPGbot());
        } catch (TelegramApiException e) {
            e.printStackTrace();
        }

    }
}