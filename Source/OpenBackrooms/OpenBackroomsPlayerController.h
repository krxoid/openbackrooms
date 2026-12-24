#pragma once

#include "CoreMinimal.h"
#include "GameFramework/PlayerController.h"
#include "OpenBackroomsPlayerController.generated.h"

UCLASS()
class OPENBACKROOMS_API AOpenBackroomsPlayerController : public APlayerController
{
	GENERATED_BODY()

public:
	AOpenBackroomsPlayerController();

	virtual void BeginPlay() override;
	virtual void PlayerTick(float DeltaTime) override;

	bool IsCursorCaptured() const { return bCursorCaptured; }

	/**
	 * Returns this frame's mouse movement if the cursor is captured, or zero
	 * while the cursor is released. The first delta after recapture is dropped
	 * to avoid a camera jump.
	 */
	void GetLookDelta(float& OutDeltaX, float& OutDeltaY);

private:
	void SetCursorCaptured(bool bCapture);

	bool bCursorCaptured = true;
	bool bDropNextLookDelta = true;
};
