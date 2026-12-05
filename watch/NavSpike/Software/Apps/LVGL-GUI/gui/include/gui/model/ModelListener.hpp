/**
 ******************************************************************************
 * @file    ModelListener.hpp
 * @brief   Events the Model raises towards the active screen.
 ******************************************************************************
 */

#ifndef MODEL_LISTENER_HPP
#define MODEL_LISTENER_HPP

#include <cstdint>

class Model;

class ModelListener
{
public:
    ModelListener() : model(nullptr) {}
    virtual ~ModelListener() = default;

    void bind(Model* m) { model = m; }

    /// The latest contents of the phone's inbox file.
    virtual void onNavText(uint32_t updates, const char* text)
    {
        (void)updates; (void)text;
    }

protected:
    Model* model;
};

#endif // MODEL_LISTENER_HPP
