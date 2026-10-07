# ZDT-HS (Zero Down Time Hot Swapping)

> **Zero Down Time Hot Swapping of AI models with Complete Governance LifeCycle**

## 📖 Overview

**ZDT-HS** is a robust framework designed to manage the lifecycle of AI models in production. It enables **Zero Down Time (ZDT)** and **Hot Swapping** of models, ensuring that your AI services remain highly available and responsive even during model updates or rollbacks. 

Coupled with a **Complete Governance LifeCycle**, ZDT-HS provides out-of-the-box support for version control, deployment workflows, and performance monitoring, giving you full control over your AI deployments using the robust ONNX Runtime.

## ✨ Key Features

- **Zero Downtime Deployments:** Seamlessly route traffic to new models without dropping requests.
- **Hot Swapping:** Swap models in memory on-the-fly without restarting the inference server.
- **Model Governance:** End-to-end lifecycle management including safe eviction of stale models through a background watchdog.
- **Performance Monitoring:** Track inference counters and system memory footprint, including Native Memory Tracking (NMT) and Windows Process Working Set.

## 🛠️ Tech Stack
- **Java 21**
- **Spring Boot 4.0**
- **ONNX Runtime** for high-performance AI inference
- **Micrometer** for metrics tracking

## 🚀 Getting Started

### Prerequisites
- JDK 21
- Maven
- (Optional) `jcmd` available in PATH for JVM Native Memory Tracking in the dashboard.

### Installation & Running

1. **Clone the repository and navigate to the project code directory:**
   ```bash
   cd ZDT-HS
   ```

2. **Build the project:**
   ```bash
   mvn clean install
   ```

3. **Run the Spring Boot application:**
   ```bash
   mvn spring-boot:run
   ```
   *The server will start on port `8081`.*

## 📡 API Reference

### Admin Endpoints (`/admin/models`)
Manage the lifecycle and swapping of ONNX models.

- `POST /load?versionId={id}&path={path}`: Load an ONNX model into memory.
  - *Example using built-in models:* `/admin/models/load?versionId=v1&path=src/main/resources/models/model-v1.onnx`
- `POST /swap?versionId={id}`: Hot swap the active model to a loaded version with zero downtime. Active requests on the old model will complete safely before it is evicted.
- `GET /current`: Retrieve the current active model version ID.

### Inference Endpoints (`/infer`)
Run inference against the active model.

- `POST /`: Perform inference on the active model. 
  - **Payload:** `{"data": [...], "shape": [...]}`
- `POST /slow?sleepMs=5000`: Perform inference with a simulated delay. Useful for testing zero-downtime hot swapping while requests are in-flight.

### Dashboard & Metrics
Monitor system performance, model instances, and memory footprint.

- **UI Dashboard:** Available at [http://localhost:8081/dashboard.html](http://localhost:8081/dashboard.html)
- `GET /api/dashboard/state`: Returns internal JVM metrics, Native Memory Tracking (NMT) usage, Process Working Set, and active/stale model instances.
- **Actuator Metrics:** Standard Spring Boot Actuator endpoints are exposed at `/actuator/health` and `/actuator/metrics`.

## 🤝 Contributing

Contributions, issues, and feature requests are welcome!

## 📝 License

This project is licensed under the MIT License.
