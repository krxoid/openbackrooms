#include "OpenBackroomsPlayerController.h"

#include "Engine/World.h"
#include "GameFramework/Pawn.h"

AOpenBackroomsPlayerController::AOpenBackroomsPlayerController()
{
	bShowMouseCursor = false;
	bEnableClickEvents = false;
	bEnableMouseOverEvents = false;
}

void AOpenBackroomsPlayerController::BeginPlay()
{
	Super::BeginPlay();

	// Start captured and game-only, matching the Java GLFW cursor-disabled mode.
	bCursorCaptured = true;
	bShowMouseCursor = false;
	FInputModeGameOnly InputMode;
	InputMode.SetConsumeCaptureMouseDown(false);
	SetInputMode(InputMode);
	bDropNextLookDelta = true;
}

void AOpenBackroomsPlayerController::PlayerTick(float DeltaTime)
{
	Super::PlayerTick(DeltaTime);

	if (WasInputKeyJustPressed(EKeys::Escape))
	{
		SetCursorCaptured(!bCursorCaptured);
	}
	else if (!bCursorCaptured && WasInputKeyJustPressed(EKeys::LeftMouseButton))
	{
		SetCursorCaptured(true);
	}
}

void AOpenBackroomsPlayerController::GetLookDelta(float& OutDeltaX, float& OutDeltaY)
{
	OutDeltaX = 0.0f;
	OutDeltaY = 0.0f;

	if (!bCursorCaptured || !PlayerInput)
	{
		return;
	}

	GetInputMouseDelta(OutDeltaX, OutDeltaY);

	if (bDropNextLookDelta)
	{
		OutDeltaX = 0.0f;
		OutDeltaY = 0.0f;
		bDropNextLookDelta = false;
	}
}

void AOpenBackroomsPlayerController::SetCursorCaptured(bool bCapture)
{
	if (bCursorCaptured == bCapture)
	{
		return;
	}

	bCursorCaptured = bCapture;
	bDropNextLookDelta = true;

	if (bCapture)
	{
		bShowMouseCursor = false;
		FInputModeGameOnly InputMode;
		InputMode.SetConsumeCaptureMouseDown(false);
		SetInputMode(InputMode);
	}
	else
	{
		bShowMouseCursor = true;
		FInputModeGameAndUI InputMode;
		InputMode.SetLockMouseToViewportBehavior(EMouseLockMode::DoNotLock);
		InputMode.SetHideCursorDuringCapture(false);
		SetInputMode(InputMode);
	}
}
