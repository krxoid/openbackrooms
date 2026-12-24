#pragma once

#include "CoreMinimal.h"
#include "GameFramework/Pawn.h"
#include "OpenBackroomsPawn.generated.h"

class UCameraComponent;
class USceneComponent;

UCLASS()
class OPENBACKROOMS_API AOpenBackroomsPawn : public APawn
{
	GENERATED_BODY()

public:
	AOpenBackroomsPawn();

	virtual void BeginPlay() override;
	virtual void Tick(float DeltaSeconds) override;

private:
	void ApplyInitialView();
	void UpdateCameraFieldOfView();

	UPROPERTY()
	TObjectPtr<USceneComponent> SceneRoot;

	UPROPERTY()
	TObjectPtr<UCameraComponent> Camera;

	bool bInitialViewApplied = false;
};
