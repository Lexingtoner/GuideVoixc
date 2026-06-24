package com.guidevoice.domain.usecase.tts;

import com.guidevoice.domain.repository.TtsRepository;
import dagger.internal.DaggerGenerated;
import dagger.internal.Factory;
import dagger.internal.QualifierMetadata;
import dagger.internal.ScopeMetadata;
import javax.annotation.processing.Generated;
import javax.inject.Provider;

@ScopeMetadata
@QualifierMetadata
@DaggerGenerated
@Generated(
    value = "dagger.internal.codegen.ComponentProcessor",
    comments = "https://dagger.dev"
)
@SuppressWarnings({
    "unchecked",
    "rawtypes",
    "KotlinInternal",
    "KotlinInternalInJava",
    "cast",
    "deprecation",
    "nullness:initialization.field.uninitialized"
})
public final class StopCurrentTtsUseCase_Factory implements Factory<StopCurrentTtsUseCase> {
  private final Provider<TtsRepository> ttsRepositoryProvider;

  public StopCurrentTtsUseCase_Factory(Provider<TtsRepository> ttsRepositoryProvider) {
    this.ttsRepositoryProvider = ttsRepositoryProvider;
  }

  @Override
  public StopCurrentTtsUseCase get() {
    return newInstance(ttsRepositoryProvider.get());
  }

  public static StopCurrentTtsUseCase_Factory create(
      Provider<TtsRepository> ttsRepositoryProvider) {
    return new StopCurrentTtsUseCase_Factory(ttsRepositoryProvider);
  }

  public static StopCurrentTtsUseCase newInstance(TtsRepository ttsRepository) {
    return new StopCurrentTtsUseCase(ttsRepository);
  }
}
