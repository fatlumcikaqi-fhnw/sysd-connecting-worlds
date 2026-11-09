package ch.fhnw.sysd.connectingworlds;

import io.smallrye.config.ConfigMapping;

import java.util.List;

@ConfigMapping(prefix = "app")
public interface IWorld {

    // names of the bots = names of their queues
    List<String> chatbots();

}
