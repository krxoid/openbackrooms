#include "OpenBackroomsGameMode.h"

#include "Engine/World.h"
#include "OpenBackroomsPawn.h"
#include "OpenBackroomsPlayerController.h"
#include "OpenBackroomsWorld.h"

AOpenBackroomsGameMode::AOpenBackroomsGameMode()
{
	DefaultPawnClass = AOpenBackroomsPawn::StaticClass();
	PlayerControllerClass = AOpenBackroomsPlayerController::StaticClass();
}

void AOpenBackroomsGameMode::BeginPlay()
{
	Super::BeginPlay();

	if (UWorld* World = GetWorld())
	{
		World->SpawnActor<AOpenBackroomsWorld>(
			AOpenBackroomsWorld::StaticClass(),
			FVector::ZeroVector,
			FRotator::ZeroRotator);
	}
}
