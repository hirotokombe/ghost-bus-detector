package com.hirokombe.ghostbus.api;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/vehicles")
public class LiveVehicleController {

    private final LiveVehicleRepository vehicles;

    public LiveVehicleController(LiveVehicleRepository vehicles) {
        this.vehicles = vehicles;
    }

    @GetMapping("/live")
    public LiveVehiclesResponse live() {
        return LiveVehiclesResponse.from(vehicles.findNewest());
    }
}