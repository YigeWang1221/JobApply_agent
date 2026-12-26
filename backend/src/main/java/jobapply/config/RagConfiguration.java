package jobapply.config;

import java.time.Clock;
import java.time.Duration;
import jobapply.memory.ExperienceIndex;
import jobapply.memory.ExperienceModel;
import jobapply.memory.OperationDistiller;
import jobapply.persistence.StorageLayout;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 跨工作台的经验检索（C022）：本地嵌入模型和向量索引。启动时不下载、不在启动线程上做嵌入；模型已在本地时索引在后台
 * 对一遍。还没选数据位置（C017）时不启动索引，免得在默认位置建文件夹。
 */
@Configuration
public class RagConfiguration {

    @Bean(destroyMethod = "close")
    ExperienceModel experienceModel(StorageLayout layout,
                                    @Value("${jobapply.rag.model-url:" + ExperienceModel.DEFAULT_BASE_URL + "}")
                                    String modelUrl,
                                    // 最后一次算向量后多久卸下模型（C029）
                                    @Value("${jobapply.rag.model-idle:5m}") Duration idle) {
        return new ExperienceModel(layout.ragModelDir(), modelUrl, idle);
    }

    @Bean(destroyMethod = "close")
    ExperienceIndex experienceIndex(StorageLayout layout, ExperienceModel model, StorageLocation location) {
        ExperienceIndex index = new ExperienceIndex(layout, model);
        if (!location.needsChoice()) {
            index.start();
        }
        return index;
    }

    /** 操作经验蒸馏（P-006 T04）：辅助模型（没有时主模型），启动后与每次投递段收尾后在后台增量做。 */
    @Bean(destroyMethod = "close")
    OperationDistiller operationDistiller(StorageLayout layout, Clock clock, ModelRegistry models,
                                          ExperienceIndex index, StorageLocation location) {
        OperationDistiller distiller = new OperationDistiller(layout, clock, models::auxiliaryOrMain, index);
        if (!location.needsChoice()) {
            distiller.start();
        }
        return distiller;
    }
}
