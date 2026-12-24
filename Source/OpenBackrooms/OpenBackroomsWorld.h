#pragma once

#include "CoreMinimal.h"
#include "GameFramework/Actor.h"
#include "OpenBackroomsWorld.generated.h"

class UMaterialInterface;
class UProceduralMeshComponent;
class URectLightComponent;
class USceneComponent;

/** A single streamed 16 m architectural chunk and the panel positions it owns. */
USTRUCT()
struct FBackroomsChunkData
{
	GENERATED_BODY()

	UPROPERTY()
	FIntPoint Coord = FIntPoint::ZeroValue;

	UPROPERTY()
	TObjectPtr<UProceduralMeshComponent> Mesh = nullptr;

	/** World-space UE positions of the panel light sources in this chunk. */
	TArray<FVector> PanelPositions;
};

/**
 * Infinite, deterministic, seeded Backrooms chunk streamer.
 *
 * Chunks are generated around the player and unloaded behind them. Geometry is
 * emitted into UProceduralMeshComponent sections (wallpaper, carpet, ceiling
 * and light panel); a fixed pool of URectLightComponents is moved between the
 * active chunks around the player.
 */
UCLASS()
class OPENBACKROOMS_API AOpenBackroomsWorld : public AActor
{
	GENERATED_BODY()

public:
	AOpenBackroomsWorld();

	virtual void BeginPlay() override;
	virtual void Tick(float DeltaSeconds) override;

	/** Number of panel light sources currently active around the player. */
	UPROPERTY(VisibleAnywhere, Category = "Backrooms")
	int32 PanelLightCount = 0;

	/** Number of streamed chunks currently loaded. */
	UPROPERTY(VisibleAnywhere, Category = "Backrooms")
	int32 LoadedChunkCount = 0;

private:
	void InitializeLightPool();
	void BuildChunk(const FIntPoint& ChunkCoord);
	void UnloadChunkAt(int32 Index);
	FBackroomsChunkData* FindChunk(const FIntPoint& ChunkCoord);
	void UpdateStreaming();
	void RefreshActiveLights();
	void UpdatePanelShadows(float DeltaSeconds);
	FIntPoint GetPlayerChunk() const;

	UPROPERTY()
	TObjectPtr<USceneComponent> SceneRoot;

	UPROPERTY()
	TArray<FBackroomsChunkData> LoadedChunks;

	UPROPERTY()
	TArray<TObjectPtr<URectLightComponent>> PanelLights;

	UPROPERTY()
	TArray<TObjectPtr<UMaterialInterface>> SectionMaterials;

	TArray<FIntPoint> PendingChunks;
	TArray<int32> ShadowedLightIndices;

	FIntPoint LastPlayerChunk = FIntPoint::ZeroValue;
	int32 ActiveLightCount = 0;
	float ShadowUpdateAccumulator = 0.0f;
	bool bHasPlayerChunk = false;
	bool bLightsDirty = true;
};
