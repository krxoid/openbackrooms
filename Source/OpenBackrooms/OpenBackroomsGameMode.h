#pragma once

#include "CoreMinimal.h"
#include "GameFramework/GameModeBase.h"
#include "OpenBackroomsGameMode.generated.h"

UCLASS()
class OPENBACKROOMS_API AOpenBackroomsGameMode : public AGameModeBase
{
	GENERATED_BODY()

public:
	AOpenBackroomsGameMode();

	virtual void BeginPlay() override;
};
